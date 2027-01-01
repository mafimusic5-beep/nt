"""Regression coverage for stale assignments left by deleting a pool node."""
from contextlib import ExitStack
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import httpx
import pool_reservation_bridge as bridge
import storage


class TestDeletedNodeRecovery(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        db_path = str(Path(stack.enter_context(TemporaryDirectory())) / 'legacy.sqlite3')
        stack.enter_context(patch.object(storage, 'DATABASE_PATH', db_path))
        storage.init_storage()
        self.code = storage.create_checkout_code('personal', 1)['code']
        self.device = 'test-device'
        with storage.connect() as con:
            con.execute(
                'INSERT INTO code_devices(code, device_id, activated_at) VALUES (?, ?, ?)',
                (self.code, self.device, storage.now_iso()),
            )
        self.old = {
            'pool_assignment_id': 17,
            'pool_node_id': 3,
            'pool_status': 'active',
            'pool_config': 'vless://old-test-config',
        }
        storage.save_device_pool_assignment(self.code, self.device, self.old)
        self.new = {
            'pool_assignment_id': 18,
            'pool_node_id': 1,
            'pool_status': 'pending',
            'pool_config': 'vless://new-test-config',
            'pool_confirmation_token': 't' * 43,
            'confirmation_required': True,
        }
        self.prepare = stack.enter_context(patch.object(
            bridge, 'prepare_assignment', return_value=dict(self.new),
        ))
        self.confirm = stack.enter_context(patch.object(
            bridge, 'confirm_assignment', return_value={'status': 'active'},
        ))
        stack.enter_context(patch.object(bridge, 'is_enabled', return_value=True))
        self.post = stack.enter_context(patch.object(bridge.httpx, 'post'))

    def assert_recovered(self):
        result = bridge.refresh_stored_assignment(self.code, self.device, node_id=1)
        self.prepare.assert_called_once()
        self.assertEqual(self.prepare.call_args.kwargs['node_id'], 1)
        self.confirm.assert_called_once_with(18, 't' * 43)
        self.assertEqual(result['pool_status'], 'active')
        cached = storage.get_device_pool_assignment(self.code, self.device)
        self.assertEqual(cached['pool_assignment_id'], 18)
        self.assertEqual(cached['pool_node_id'], 1)
        self.assertEqual(cached['pool_status'], 'active')
        self.assertEqual(cached['pool_confirmation_token'], '')
        self.assertIsNotNone(storage.get_device_pool_entitlement(self.code, self.device))
        self.post.assert_called_once()
        self.assertEqual(self.post.call_args.kwargs['json'], {'assignment_id': 17})

    def test_missing_old_assignment_recovers(self):
        self.post.return_value = httpx.Response(404, json={'detail': 'assignment_not_found'})
        self.assert_recovered()

    def test_normal_node_switch_still_recovers(self):
        self.post.return_value = httpx.Response(200, json={'status': 'revoked'})
        self.assert_recovered()

    def test_other_release_failures_leave_mapping_in_place(self):
        for status, reason in [
            (403, 'not_authorized'),
            (403, 'assignment_not_found'),
            (500, 'assignment_not_found'),
            (404, 'unknown_route'),
            (409, 'assignment_maintenance_in_progress'),
            (503, 'pool_backend_unreachable'),
        ]:
            with self.subTest(reason=reason):
                self.post.return_value = httpx.Response(status, json={'detail': reason})
                with self.assertRaises(bridge.PoolBridgeError) as error:
                    bridge.refresh_stored_assignment(self.code, self.device, node_id=1)
                self.assertEqual(error.exception.reason, reason)
                self.prepare.assert_not_called()
                self.confirm.assert_not_called()
                cached = storage.get_device_pool_assignment(self.code, self.device)
                self.assertEqual(cached['pool_assignment_id'], 17)
                self.assertEqual(cached['pool_node_id'], 3)
                self.assertEqual(cached['pool_status'], 'active')

    def test_same_node_does_not_release_current_assignment(self):
        self.new['pool_node_id'] = 3
        self.prepare.return_value = dict(self.new)
        result = bridge.refresh_stored_assignment(self.code, self.device, node_id=3)
        self.post.assert_not_called()
        self.prepare.assert_called_once()
        self.confirm.assert_called_once()
        self.assertEqual(result['pool_node_id'], 3)


if __name__ == '__main__':
    unittest.main()
