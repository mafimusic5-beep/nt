"""Local Android emulator fixtures. Never connects to the production pool."""

import os
import secrets
from pathlib import Path
import socketserver
import sqlite3
import sys
import tempfile
import threading
import time


PAYLOAD = bytes(range(251)) * (2 * 1024 * 1024 // 251) + bytes(range(2 * 1024 * 1024 % 251))
LOCAL = "127.0.0.1"
AVAILABLE = threading.Event()
AVAILABLE.set()


class Stream(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(12)
        if AVAILABLE.is_set():
            self.request.sendall(PAYLOAD)


class AuditTCP(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(4)
        marker = self.request.recv(64).decode("ascii", errors="replace").strip()
        print(f"TCP_MARKER {marker}", flush=True)
        self.request.sendall(f"ACK:{marker}".encode())


class AuditUDP(socketserver.BaseRequestHandler):
    def handle(self):
        packet, sock = self.request
        marker = packet.decode("ascii", errors="replace").strip()
        print(f"UDP_MARKER {marker}", flush=True)
        sock.sendto(f"ACK:{marker}".encode(), self.client_address)


def serve(database):
    os.environ["DATABASE_PATH"] = str(database)
    os.environ["DEFAULT_SERVER_CONFIG"] = ""
    gate_key = secrets.token_urlsafe(32)
    os.environ["DEVICE_GATE_API_KEY"] = gate_key
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "orchestrator"))

    import api
    import pool_reservation_bridge
    import storage
    import uvicorn

    state = {"reject_russia": True, "attempted": []}

    @api.app.get("/__qa/new-profile")
    def create_profile():
        state["reject_russia"] = True
        state["attempted"] = []
        code = storage.create_checkout_code("personal", 1, customer="isolated-android-qa")
        return {"access_key": code["code"], "fixture_gate_key": gate_key}

    @api.app.post("/__qa/stream")
    def set_stream(data: dict):
        if data["available"]:
            AVAILABLE.set()
        else:
            AVAILABLE.clear()
        return {"available": AVAILABLE.is_set()}

    @api.app.post("/__qa/expire")
    def expire(data: dict):
        with sqlite3.connect(database) as connection:
            changed = connection.execute(
                "UPDATE code_devices SET vpn_session_expires_at_epoch = ? WHERE vpn_session_id = ?",
                (int(time.time()) - 1, data["session_id"]),
            ).rowcount
        return {"changed": changed}

    @api.app.get("/__qa/policy-attempts")
    def policy_attempts():
        return {"attempted": state["attempted"]}

    def refresh_assignment(raw_code, device_id, *, node_id):
        if node_id != 3:
            raise pool_reservation_bridge.PoolBridgeError("invalid_fixture_node", 400)
        assignment = {
            "pool_assignment_id": 17,
            "pool_status": "active",
            "pool_node_id": node_id,
            "pool_node_name": "isolated-fixture",
            "pool_region": "qa",
            "pool_config": "isolated-fixture-config",
            "pool_gate_server_name": "gate.fixture.invalid",
            "pool_gate_spki_sha256": "a" * 64,
            "pool_client_port": 18443,
        }
        storage.save_device_pool_assignment(raw_code, device_id, assignment)
        return assignment

    def acknowledge_policy(path, body):
        if path != "/api/v1/internal/pool/assignments/policy" or body["assignment_id"] != 17:
            raise AssertionError("unexpected pool fixture operation")
        policy = body["traffic_policy"]
        state["attempted"].append(policy)
        if policy == "russia" and state["reject_russia"]:
            state["reject_russia"] = False
            return {"ok": False}
        return {"ok": True}

    def release_assignment(assignment_id):
        if assignment_id != 17:
            raise AssertionError("unexpected pool fixture release")

    api.pool_bridge_enabled = lambda: True
    api.refresh_stored_assignment = refresh_assignment
    api.release_assignment = release_assignment
    pool_reservation_bridge._request = acknowledge_policy

    with (
        socketserver.ThreadingTCPServer((LOCAL, 18100), Stream) as stream,
        socketserver.ThreadingTCPServer((LOCAL, 18101), AuditTCP) as tcp,
        socketserver.ThreadingUDPServer((LOCAL, 18101), AuditUDP) as udp,
    ):
        for server in (stream, tcp, udp):
            server.daemon_threads = True
            threading.Thread(target=server.serve_forever, daemon=True).start()
        uvicorn.run(api.app, host=LOCAL, port=18102, access_log=False)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="skryon-android-qa-") as directory:
        serve(Path(directory) / "acceptance.sqlite3")
