import os
import re
from pathlib import Path
from uuid import uuid4

import psycopg
import pytest
from app.copilot.repository import GenerationRepository
from app.orchestration.crypto import ResultCipher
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


def test_copilot_text_quota_is_separate_from_chat():
    migrations = load_migrations(MIGRATIONS_DIR)
    migration = next(m for m in migrations if m.filename == "010_copilot_text_quota.sql")
    assert migrations.index(migration) == 9
    assert "CREATE TABLE ai_copilot_text_quota" in migration.sql
    assert "generation_id UUID NOT NULL UNIQUE" in migration.sql
    assert "ON ai_copilot_text_quota (requester_ref, day)" in migration.sql
    assert "ai_quota_runs" not in migration.sql
    assert "ai_runs" not in migration.sql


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


@pytest.mark.integration
def test_copilot_migration_expands_existing_schema_on_postgres():
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = sql.Identifier("ai_copilot_test_" + uuid4().hex)
    with psycopg.connect(dsn, autocommit=True) as connection:
        connection.execute(sql.SQL("CREATE SCHEMA {}").format(schema))
        try:
            connection.execute(sql.SQL("SET search_path TO {}").format(schema))
            migrations = load_migrations(MIGRATIONS_DIR)
            before_copilot = [m for m in migrations if m.filename < "009_copilot.sql"]
            copilot = next(m for m in migrations if m.filename == "009_copilot.sql")
            assert migrate(connection, before_copilot) == 8
            assert migrate(connection, [*before_copilot, copilot]) == 1
            assert migrate(connection, migrations) == len(migrations) - 9

            tables = connection.execute(
                "SELECT tablename FROM pg_tables WHERE schemaname = current_schema()"
            ).fetchall()
            assert {
                "generation_artifacts", "generation_images", "ai_settings",
                "ai_image_neuron_usage", "ai_banner_quota",
                "ai_copilot_text_quota", "banner_backgrounds",
            } <= {row[0] for row in tables}

            settings = connection.execute(
                "SELECT setting_key, setting_value, value_type, updated_by FROM ai_settings"
            ).fetchall()
            assert settings == [
                ("banner.dailyGenerationsPerOrganizer", "5", "integer", "migration")
            ]

            generation_id = uuid4()
            connection.execute(
                """
                INSERT INTO generation_artifacts (id, requester_ref, type, encrypted_input,
                                                  expires_at)
                VALUES (%s, 'organizer', 'BANNER', %s, now() + interval '24 hours')
                """,
                (generation_id, b"test-ciphertext"),
            )
            for statement in (
                """
                INSERT INTO ai_budget_reservations
                    (id, run_id, generation_id, requester_ref, feature, period_start,
                     period_end, amount, state, expires_at)
                VALUES (%s, %s, %s, 'organizer', 'COPILOT', now(),
                        now() + interval '1 day', 0, 'RESERVED', now())
                """,
                """
                INSERT INTO ai_usage_events
                    (id, run_id, generation_id, provider_request_ref, execution_attempt,
                     pricing_version, input_tokens, output_tokens, estimated_cost, state)
                VALUES (%s, %s, %s, 'copilot-test', 1, 'v1', 0, 0, 0, 'SETTLED')
                """,
            ):
                # Fail before checking the run FK when selecting more than one owner.
                for run_id, owner in ((None, None), (uuid4(), generation_id)):
                    with pytest.raises(psycopg.errors.CheckViolation, match="one_owner_check"):
                        connection.execute(statement, (uuid4(), run_id, owner))
                connection.execute(statement, (uuid4(), None, generation_id))

            _assert_copilot_expiry_purge(connection, generation_id)
        finally:
            connection.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(schema))


def _assert_copilot_expiry_purge(connection, unexpired_id):
    cases = (
        ("SUCCEEDED", b"input", b"result", True, "SUCCEEDED", 7),
        ("FAILED", b"input", None, True, "FAILED", 7),
        ("QUEUED", b"input", None, False, "EXPIRED", 8),
        ("RUNNING", b"input", None, True, "EXPIRED", 8),
        ("SUCCEEDED", b"", b"result", False, "SUCCEEDED", 7),
        ("CANCELLED", b"", None, True, "CANCELLED", 7),
    )
    expected = {}
    for status, encrypted_input, encrypted_result, has_image, final_status, version in cases:
        generation_id = uuid4()
        connection.execute(
            """
            INSERT INTO generation_artifacts (
                id, requester_ref, type, status, version, encrypted_input, encrypted_result,
                expires_at, lease_owner, lease_until
            )
            VALUES (%s, 'organizer', 'BANNER', %s, 7, %s, %s,
                    now() - interval '1 hour', 'worker', now() - interval '1 hour')
            """,
            (generation_id, status, encrypted_input, encrypted_result),
        )
        if has_image:
            connection.execute(
                """
                INSERT INTO generation_images (id, generation_id, mime_type, width, height, data)
                VALUES (%s, %s, 'image/png', 64, 64, %s)
                """,
                (uuid4(), generation_id, b"image"),
            )
        expected[generation_id] = (final_status, version, b"", None, None, None)

    repo = GenerationRepository(connection, ResultCipher(bytes(range(32))))
    assert repo.purge_expired() == len(cases)
    assert repo.purge_expired() == 0
    rows = connection.execute(
        """
        SELECT id, status, version, encrypted_input, encrypted_result, lease_owner, lease_until
        FROM generation_artifacts
        """
    ).fetchall()
    expected[unexpired_id] = ("QUEUED", 1, b"test-ciphertext", None, None, None)
    assert {row[0]: row[1:] for row in rows} == expected
    assert connection.execute("SELECT id FROM generation_images").fetchall() == []
