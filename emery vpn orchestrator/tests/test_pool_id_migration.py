"""SQLite upgrade tests against real Alembic revisions and a disposable database."""

import os
from pathlib import Path
import sqlite3
import subprocess
import sys

import pytest


def migrate(path, revision, action="upgrade", *, expect_success=True):
    result = subprocess.run(
        [sys.executable, "-m", "alembic", action, revision],
        cwd=Path(__file__).resolve().parents[1],
        env={**os.environ, "DB_URL": f"sqlite:///{path}"},
        capture_output=True, text=True, timeout=60,
    )
    assert (result.returncode == 0) == expect_success, result.stderr
    return result.stderr


def insert_pair(db, key):
    node_id = db.execute(
        """INSERT INTO vpn_nodes(region_code, name, provider, status, endpoint,
            config_payload, created_at, updated_at)
            VALUES ('auto', ?, 'manual', 'active', '203.0.113.1', '',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""", (key,)
    ).lastrowid
    assignment_id = db.execute(
        """INSERT INTO vpn_assignments(subject_type, subject_key, entitlement_hash,
            entitlement_expires_at, node_id, client_uuid, client_port, created_at, updated_at)
            VALUES ('legacy_device', ?, 'hash', CURRENT_TIMESTAMP, ?, ?, 24000,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""", (key, node_id, key)
    ).lastrowid
    return node_id, assignment_id


@pytest.mark.parametrize("populated", [True, False])
def test_upgrade_pool_id_history(tmp_path, populated):
    path = tmp_path / "pool.db"
    migrate(path, "0014_cap_pool_speed_50")
    with sqlite3.connect(path) as db:
        if populated:
            insert_pair(db, "keep")
        before = {name: db.execute(f"SELECT * FROM {name}").fetchall()
                  for name in ("vpn_nodes", "vpn_assignments")}
        db.executemany(
            """INSERT INTO audit_logs(actor_type, actor_id, action, entity_type,
                entity_id, details, created_at) VALUES ('system', 'test', 'history',
                ?, ?, '{}', CURRENT_TIMESTAMP)""",
            [("vpn_node", "300"), ("vpn_node", "9"), ("vpn_assignment", "45"),
             ("vpn_node", "9000x"), ("unrelated", "4000")],
        )
    migrate(path, "0015_pool_unique_ids")
    with sqlite3.connect(path) as db:
        db.execute("PRAGMA foreign_keys=ON")
        for table, rows in before.items():
            assert db.execute(f"SELECT * FROM {table}").fetchall() == rows
        assert db.execute("PRAGMA foreign_key_check").fetchall() == []
        node, assignment = insert_pair(db, "second")
        assert (node, assignment) == (301, 46)
        with pytest.raises(sqlite3.IntegrityError):
            db.execute("UPDATE vpn_assignments SET node_id=9999")
        with pytest.raises(sqlite3.IntegrityError):
            insert_pair(db, "second")
        db.execute("DELETE FROM vpn_assignments WHERE id=?", (assignment,))
        db.execute("DELETE FROM vpn_nodes WHERE id=?", (node,))
    migrate(path, "0014_cap_pool_speed_50", "downgrade")
    migrate(path, "0015_pool_unique_ids")
    with sqlite3.connect(path) as db:
        next_node, next_assignment = insert_pair(db, "third")
        assert next_node > node and next_assignment > assignment


def test_unexpected_trigger_aborts_both_table_changes(tmp_path):
    path = tmp_path / "guarded.db"
    migrate(path, "0014_cap_pool_speed_50")
    with sqlite3.connect(path) as db:
        insert_pair(db, "keep")
        db.execute("""CREATE TRIGGER custom_trigger AFTER INSERT ON vpn_assignments
                      BEGIN SELECT 1; END""")
        schema = db.execute("SELECT sql FROM sqlite_master ORDER BY name").fetchall()
    assert "custom triggers" in migrate(path, "0015_pool_unique_ids", expect_success=False)
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT sql FROM sqlite_master ORDER BY name").fetchall() == schema
        assert db.execute("SELECT name FROM vpn_nodes").fetchall() == [("keep",)]
