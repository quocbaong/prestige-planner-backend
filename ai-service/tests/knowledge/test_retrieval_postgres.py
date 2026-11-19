import os
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from uuid import uuid4

import psycopg
import pytest
from app.config import Settings
from app.knowledge.retrieval import retrieve
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from psycopg import sql
from psycopg.conninfo import make_conninfo
from psycopg_pool import ConnectionPool


@pytest.fixture
def database():
    dsn = os.getenv("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "be07_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as conn:
        conn.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        conn.execute(sql.SQL("SET search_path TO {}, public").format(sql.Identifier(schema)))
        migrate(conn, load_migrations(MIGRATIONS_DIR))
    pool = ConnectionPool(make_conninfo(dsn, options=f"-c search_path={schema},public"), open=True)
    pool.wait()
    try:
        yield pool
    finally:
        pool.close()
        with psycopg.connect(dsn, autocommit=True) as conn:
            conn.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


@pytest.mark.integration
@pytest.mark.anyio
async def test_public_acl_and_vietnamese_keyword(database):
    now = datetime.now(UTC)
    event, other = uuid4(), uuid4()
    vector = [1.0] + [0.0] * 767
    ids = {}

    def insert(conn, name, scope="PLATFORM_PUBLIC", event_id=None, status="APPROVED",
               index="READY", active=True, expires=None, content="hoàn tiền đêm"):
        doc, chunk = uuid4(), uuid4()
        ids[name] = chunk
        private = scope == "EVENT_OWNER_ONLY"
        conn.execute("INSERT INTO knowledge_documents (id,scope,event_id,source_type,created_by) "
                     "VALUES (%s,%s,%s,%s,'test')", (doc, scope, event_id,
                     "PLATFORM_FAQ" if event_id is None else "EVENT_FAQ"))
        conn.execute("INSERT INTO knowledge_document_versions "
                     "(document_id,document_version,scope,title,text,text_ciphertext,text_key_id,"
                     "locale,checksum,approval_status,index_status,effective_to) "
                     "VALUES (%s,1,%s,%s,%s,%s,%s,'vi-VN','hash',%s,%s,%s)",
                     (doc, scope, name, None if private else content, b'x' if private else None,
                      b'k' if private else None, status, index, expires))
        if active:
            conn.execute("UPDATE knowledge_documents SET active_version=1 WHERE id=%s", (doc,))
        conn.execute("INSERT INTO knowledge_chunks (id,document_id,document_version,scope,"
                     "chunk_index,content,content_ciphertext,content_key_id,token_estimate,"
                     "embedding,embedding_provider,embedding_model,embedding_dim,"
                     "embedding_version) "
                     "VALUES (%s,%s,1,%s,0,%s,%s,%s,1,%s::public.vector,'gemini',"
                     "'gemini-embedding-001',768,'test')",
                     (chunk, doc, scope, None if private else content, b'x' if private else None,
                      b'k' if private else None, str(vector)))
        return doc

    with database.connection() as conn:
        platform = insert(conn, "platform")
        insert(conn, "distractor", content="vé âm nhạc")
        insert(conn, "event", "EVENT_PUBLIC", event)
        insert(conn, "other", "EVENT_PUBLIC", other)
        insert(conn, "private", "EVENT_OWNER_ONLY", event)
        for status in ("DRAFT", "PENDING_REVIEW", "REJECTED"):
            insert(conn, status, status=status)
        insert(conn, "not-ready", index="QUEUED")
        insert(conn, "inactive", active=False)
        insert(conn, "expired", expires=now - timedelta(seconds=1))

    class EventClient:
        async def read_public(self, event_id):
            return SimpleNamespace(allowed=True, revision="42")

    settings = Settings(ai_rag_enabled=True, ai_embedding_index_version="test")

    async def search(refs, query, hook):
        return await retrieve(database, settings, EventClient(), query, refs, "PUBLIC_RAG", now,
                              uuid4(), hook, top_k=30)

    refs = [{"type": "EVENT", "eventId": str(event)}]
    result = await search(refs, "hoan tien", lambda run_id, query: vector)
    assert {row[0] for row in result.chunks} == {
        ids["platform"], ids["event"], ids["distractor"]}
    assert result.event_revision == "42"

    for client in (SimpleNamespace(read_public=deny), SimpleNamespace(read_public=unavailable)):
        result = await retrieve(database, settings, client, "hoan tien", refs, "PUBLIC_RAG", now,
                                uuid4(), lambda run_id, query: vector, top_k=30)
        assert {row[0] for row in result.chunks} == {ids["platform"], ids["distractor"]}
        assert not result.event_scope_checked
    result = await search([], "dem", lambda run_id, query: None)
    assert [row[0] for row in result.chunks] == [ids["platform"], ids["distractor"]]
    result = await search([], "hoan tien", lambda run_id, query: None)
    assert result.chunks[0][0] == ids["platform"]
    with database.connection() as conn:
        conn.execute("UPDATE knowledge_document_versions SET approval_status='WITHDRAWN', "
                     "withdrawn_at=now() WHERE document_id=%s", (platform,))
    result = await search([], "hoan tien", lambda run_id, query: vector)
    assert [row[0] for row in result.chunks] == [ids["distractor"]]


async def deny(event_id):
    return SimpleNamespace(allowed=False, revision="42")


async def unavailable(event_id):
    raise RuntimeError("unavailable")
