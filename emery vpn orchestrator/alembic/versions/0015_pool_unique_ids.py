"""Do not recycle deleted node and assignment IDs on SQLite."""

from alembic import op
import sqlalchemy as sa


revision = "0015_pool_unique_ids"
down_revision = "0014_cap_pool_speed_50"
branch_labels = None
depends_on = None


def upgrade() -> None:
    db = op.get_bind()
    if db.dialect.name != "sqlite":
        return

    # Legacy sqlite3 transaction mode does not start a transaction for DDL.
    # Take the writer lock before inspecting the current and historical IDs.
    if not db.connection.driver_connection.in_transaction:
        db.exec_driver_sql("BEGIN IMMEDIATE")
    if db.exec_driver_sql("PRAGMA foreign_keys").scalar():
        # A parent-table rebuild with enforcement enabled can trigger cascades.
        raise RuntimeError("SQLite pool migration requires an offline Alembic connection with FK enforcement off")
    if db.exec_driver_sql("PRAGMA foreign_key_check").first():
        raise RuntimeError("Resolve existing foreign key violations before migrating the pool")

    for table, entity in (("vpn_nodes", "vpn_node"), ("vpn_assignments", "vpn_assignment")):
        ddl = db.execute(sa.text(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name=:name"
        ), {"name": table}).scalar_one()
        if "AUTOINCREMENT" not in ddl.upper():
            if db.execute(sa.text(
                "SELECT 1 FROM sqlite_master WHERE type='trigger' AND tbl_name=:name"
            ), {"name": table}).first():
                raise RuntimeError(f"Review custom triggers before rebuilding {table}")
            with op.batch_alter_table(
                table, recreate="always", table_kwargs={"sqlite_autoincrement": True}
            ):
                pass

        # A deleted maximum is absent from the copied rows, including when
        # the pool is empty. Preserve any higher pre-existing sequence too.
        history = db.execute(sa.text(
            "SELECT COALESCE(MAX(CAST(entity_id AS INTEGER)), 0) FROM audit_logs "
            "WHERE entity_type=:entity AND entity_id <> '' AND entity_id NOT GLOB '*[^0-9]*'"
        ), {"entity": entity}).scalar_one()
        live = db.exec_driver_sql(f"SELECT COALESCE(MAX(id), 0) FROM {table}").scalar_one()
        floor = max(live, history)
        if floor >= 2**63 - 1:
            raise RuntimeError(f"SQLite ID range exhausted for {table}")
        db.execute(sa.text(
            "INSERT INTO sqlite_sequence(name, seq) SELECT :name, :floor "
            "WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name=:name)"
        ), {"name": table, "floor": floor})
        db.execute(sa.text(
            "UPDATE sqlite_sequence SET seq=MAX(seq, :floor) WHERE name=:name"
        ), {"name": table, "floor": floor})

    if db.exec_driver_sql("PRAGMA foreign_key_check").first():
        raise RuntimeError("Pool migration broke foreign key integrity")


def downgrade() -> None:
    # Old clients understand the same columns. Retain the high-water marks
    # rather than making retired IDs available again during an app rollback.
    pass
