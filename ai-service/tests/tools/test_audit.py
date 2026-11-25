import os
from uuid import uuid4

import psycopg
import pytest
from app.persistence.migrate import MIGRATIONS_DIR
from app.tools.audit import ToolAudit, digest
from psycopg import sql
from psycopg_pool import ConnectionPool


def test_hash_only():
    assert len(digest({"secret": "private"})) == 64
    assert "private" not in digest({"secret": "private"})


@pytest.mark.integration
def test_postgres_row_contains_only_metadata():
    dsn = os.getenv("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "tool_audit_" + uuid4().hex
    run_id = uuid4()
    with psycopg.connect(dsn, autocommit=True) as conn:
        conn.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            conn.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            conn.execute("CREATE TABLE ai_runs (id UUID PRIMARY KEY)")
            conn.execute((MIGRATIONS_DIR / "008_tool_calls.sql").read_text(encoding="utf-8"))
            conn.execute("INSERT INTO ai_runs VALUES (%s)", (run_id,))
            with ConnectionPool(dsn, kwargs={"options": f"-c search_path={schema}"}) as pool:
                ToolAudit(pool).record(run_id, 1, "getTicketDetails", digest({"id": "private"}),
                                       digest({"recipientName": "private"}), "OK", None, 10)
            row = conn.execute("SELECT * FROM ai_tool_calls").fetchone()
            columns = [column.name for column in
                       conn.execute("SELECT * FROM ai_tool_calls").description]
            assert set(columns) == {"id", "run_id", "execution_attempt", "tool", "argument_hash",
                                    "result_hash", "status", "error_code", "latency_ms",
                                    "created_at"}
            assert "private" not in str(row)
        finally:
            conn.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))
