import os
import re
from pathlib import Path
from uuid import uuid4

import psycopg
import pytest
from app.persistence.migrate import (
    MIGRATIONS_DIR,
    load_migrations,
    migrate,
    pending_migrations,
)
from psycopg import sql


def test_order_and_checksum_validation(monkeypatch):
    directory = Path("migrations")
    first = directory / "001_first.sql"
    second = directory / "002_second.sql"
    contents = {first: b"SELECT 1;", second: b"SELECT 2;"}
    monkeypatch.setattr(Path, "glob", lambda self, pattern: iter((second, first)))
    monkeypatch.setattr(Path, "read_bytes", lambda self: contents[self])
    migrations = load_migrations(directory)
    assert [item.filename for item in migrations] == ["001_first.sql", "002_second.sql"]
    applied = [(migrations[0].filename, migrations[0].checksum)]
    assert pending_migrations(migrations, applied) == migrations[1:]
    contents[first] = b"SELECT 3;"
    with pytest.raises(ValueError, match="Checksum changed"):
        pending_migrations(load_migrations(directory), applied)
    with pytest.raises(ValueError, match="history differs"):
        pending_migrations(migrations, [("000_missing.sql", "x")])


def test_sql_constraints_and_no_credentials():
    text = "\n".join(m.sql for m in load_migrations(MIGRATIONS_DIR)).lower()
    for constraint in (
        "unique (source_service, operation_key)",
        "unique (requester_ref, run_id)",
        "unique (provider_request_ref, run_id, execution_attempt)",
        "unique (actor, operation, key)",
        "event_id uuid primary key",
    ):
        assert constraint in text
    assert not re.search(r"\b(bearer|refresh_token|access_token|service_jwt|grant)\b", text)
    assert "chat_db" not in text
    pre_rag = "\n".join(
        m.sql for m in load_migrations(MIGRATIONS_DIR) if m.filename < "007"
    ).lower()
    assert "pgvector" not in pre_rag
    assert "knowledge_" not in pre_rag


def test_usage_migration_finds_original_constraint_by_columns():
    migration = (MIGRATIONS_DIR / "002_usage_quota.sql").read_text()
    assert "ai_usage_events_provider_request_ref_run_id_execution_attempt_key" not in migration
    assert "pg_constraint" in migration
    assert "pg_attribute" in migration
    assert "ARRAY['provider_request_ref', 'run_id', 'execution_attempt']" in migration
    assert "DROP CONSTRAINT %I" in migration


@pytest.mark.integration
def test_migrate_twice_on_postgres():
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "ai_migration_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as connection:
        connection.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            connection.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrations = load_migrations(MIGRATIONS_DIR)
            assert migrate(connection, migrations) == len(migrations)
            assert migrate(connection, migrations) == 0
            rows = connection.execute("SELECT filename FROM schema_migrations ORDER BY filename")
            assert [row[0] for row in rows] == [m.filename for m in migrations]
        finally:
            connection.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))
