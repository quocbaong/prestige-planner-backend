import os
from uuid import uuid4

import psycopg
import pytest
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from psycopg import sql


def test_knowledge_migration_order():
    names = [m.filename for m in load_migrations(MIGRATIONS_DIR)]
    previous = next(name for name in names if name.startswith("006_"))
    assert names.index("007_knowledge.sql") == names.index(previous) + 1
    assert all(name > "007_knowledge.sql" for name in names[names.index("007_knowledge.sql") + 1:])


def test_unaccent_migration_contains_vietnamese_characters():
    migration = (MIGRATIONS_DIR / "007_knowledge.sql").read_text(encoding="utf-8")
    assert "\u0111" in migration
    assert "\u0110" in migration
    assert "'??'" not in migration


@pytest.mark.integration
@pytest.mark.parametrize("upgrade", [False, True])
def test_knowledge_migration_on_postgres(upgrade):
    dsn = os.getenv("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    migrations = load_migrations(MIGRATIONS_DIR)
    schema = "knowledge_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as conn:
        conn.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            conn.execute(sql.SQL("SET search_path TO {}, public").format(sql.Identifier(schema)))
            if upgrade:
                migrate(conn, migrations[:-1])
                conn.execute("INSERT INTO prompt_versions (id, name, version, checksum) "
                             "VALUES (%s, 'existing', '1', 'checksum')", (uuid4(),))
                run = uuid4()
                conn.execute(
                    "INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, "
                    "source_service, operation_key, attempt, requester_ref, feature, "
                    "authorization_mode, status, deadline_at, correlation_id) VALUES "
                    "(%s, %s, %s, %s, 'chat', 'existing', 1, 'actor', 'chat', "
                    "'PUBLIC_RAG', 'QUEUED', now(), 'correlation')",
                    (run, uuid4(), uuid4(), uuid4()),
                )
                conn.execute(
                    "INSERT INTO ai_usage_events (id, provider_request_ref, run_id, "
                    "execution_attempt, pricing_version, input_tokens, output_tokens, "
                    "estimated_cost, state) VALUES (%s, 'existing', %s, 1, 'v1', 1, 1, 0, "
                    "'SETTLED')", (uuid4(), run),
                )
                conn.execute(
                    "INSERT INTO ai_budget_reservations (id, run_id, requester_ref, feature, "
                    "period_start, period_end, amount, state, expires_at) VALUES "
                    "(%s, %s, 'actor', 'chat', now(), now() + interval '1 day', 1, "
                    "'RESERVED', now())", (uuid4(), run),
                )
            migrate(conn, migrations)
            count = conn.execute("SELECT count(*) FROM prompt_versions").fetchone()[0]
            assert count == int(upgrade)
            for table in ("ai_usage_events", "ai_budget_reservations"):
                rows = conn.execute(sql.SQL("SELECT run_id, ingestion_job_id FROM {}")
                                    .format(sql.Identifier(table))).fetchall()
                assert rows == ([(run, None)] if upgrade else [])
            extensions = conn.execute(
                "SELECT extname FROM pg_extension "
                "WHERE extname IN ('vector', 'pg_trgm', 'unaccent')"
            ).fetchall()
            assert len(extensions) == 3
            assert conn.execute("SELECT ai_unaccent(lower('Đặng'))").fetchone()[0] == "dang"
            folded = conn.execute("SELECT ai_unaccent(lower('\u0110\u01b0\u1eddng'))").fetchone()
            assert folded[0] == "duong"
            assert conn.execute("SELECT ai_unaccent('?')").fetchone()[0] == "?"
            private, public = uuid4(), uuid4()
            for doc, scope, event in [(private, "EVENT_OWNER_ONLY", uuid4()),
                                      (public, "PLATFORM_PUBLIC", None)]:
                conn.execute("INSERT INTO knowledge_documents "
                             "(id, scope, event_id, source_type, created_by) "
                             "VALUES (%s, %s, %s, 'EVENT_FAQ', 'actor')", (doc, scope, event))
            insert = ("INSERT INTO knowledge_document_versions "
                      "(document_id, document_version, scope, title, text, text_ciphertext, "
                      "text_key_id, locale, checksum, approval_status, index_status) "
                      "VALUES (%s, 1, %s, 'title', %s, %s, %s, 'vi-VN', 'hash', "
                      "'DRAFT', 'NOT_INDEXED')")
            for args in [(private, "EVENT_OWNER_ONLY", "plain", None, None),
                         (public, "PLATFORM_PUBLIC", None, b"cipher", b"key")]:
                with pytest.raises(psycopg.errors.CheckViolation):
                    conn.execute(insert, args)
            conn.execute(insert, (private, "EVENT_OWNER_ONLY", None, b"cipher", b"key"))
            conn.execute(insert, (public, "PLATFORM_PUBLIC", "plain", None, None))
            job = uuid4()
            conn.execute(
                "INSERT INTO ingestion_jobs (id, document_id, document_version, action, "
                "embedding_version, state) VALUES (%s, %s, 1, 'INDEX', 'v1', 'QUEUED')",
                (job, public),
            )
            if upgrade:
                for table in ("ai_usage_events", "ai_budget_reservations"):
                    with pytest.raises(psycopg.errors.CheckViolation):
                        conn.execute(sql.SQL(
                            "UPDATE {} SET run_id = NULL, ingestion_job_id = NULL"
                        ).format(sql.Identifier(table)))
                    with pytest.raises(psycopg.errors.CheckViolation):
                        conn.execute(sql.SQL("UPDATE {} SET ingestion_job_id = %s")
                                     .format(sql.Identifier(table)), (job,))
                    conn.execute(sql.SQL("UPDATE {} SET run_id = NULL, ingestion_job_id = %s")
                                 .format(sql.Identifier(table)), (job,))
            chunk = ("INSERT INTO knowledge_chunks (id, document_id, document_version, scope, "
                     "chunk_index, content, content_ciphertext, content_key_id, token_estimate, "
                     "embedding_provider, embedding_model, embedding_dim, embedding_version) "
                     "VALUES (%s, %s, 1, %s, 0, %s, %s, %s, 1, 'gemini', 'model', %s, 'v1')")
            for args in [(uuid4(), private, "EVENT_OWNER_ONLY", "plain", None, None, 768),
                         (uuid4(), public, "PLATFORM_PUBLIC", None, b"cipher", b"key", 768),
                         (uuid4(), public, "PLATFORM_PUBLIC", "plain", None, None, 767)]:
                with pytest.raises(psycopg.errors.CheckViolation):
                    conn.execute(chunk, args)
            chunk_id, citation_id = uuid4(), uuid4()
            conn.execute(chunk, (chunk_id, public, "PLATFORM_PUBLIC", "plain", None, None, 768))
            if not upgrade:
                run = uuid4()
                conn.execute(
                    "INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, "
                    "source_service, operation_key, attempt, requester_ref, feature, "
                    "authorization_mode, status, deadline_at, correlation_id) VALUES "
                    "(%s, %s, %s, %s, 'chat', 'citation', 1, 'actor', 'chat', "
                    "'PUBLIC_RAG', 'QUEUED', now(), 'correlation')",
                    (run, uuid4(), uuid4(), uuid4()),
                )
            conn.execute(
                "INSERT INTO ai_citations (id, run_id, chunk_id, document_id, "
                "document_version, title, source_type, scope) "
                "VALUES (%s, %s, %s, %s, 1, 'title', 'EVENT_FAQ', 'PLATFORM_PUBLIC')",
                (citation_id, run, chunk_id, public),
            )
            conn.execute("DELETE FROM knowledge_chunks WHERE id=%s", (chunk_id,))
            assert conn.execute(
                "SELECT chunk_id, document_id, document_version FROM ai_citations WHERE id=%s",
                (citation_id,),
            ).fetchone() == (None, public, 1)
        finally:
            conn.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))
