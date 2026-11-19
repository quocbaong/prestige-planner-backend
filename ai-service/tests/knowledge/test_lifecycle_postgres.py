import base64
import os
from uuid import uuid4

import psycopg
import pytest
from app.config import Secret, Settings
from app.core.errors import AiError
from app.knowledge import repository
from app.knowledge.lifecycle import KnowledgeLifecycle
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from psycopg import sql
from psycopg.conninfo import make_conninfo
from psycopg_pool import ConnectionPool


@pytest.mark.integration
def test_private_read_is_owner_only_and_replay(database):
    settings = Settings(ai_knowledge_encryption_key=Secret(base64.b64encode(b"x" * 32).decode()))
    service = KnowledgeLifecycle(database, settings)
    kwargs = dict(actor="owner", key="create", title="title", text="private text",
                  locale="vi-VN", scope="EVENT_OWNER_ONLY", source_type="EVENT_FAQ",
                  event_id=uuid4(), owner_ref="owner")
    first = service.create_document(**kwargs)
    replay = service.create_document(**kwargs)
    assert first == replay and not first.replayed and replay.replayed
    assert service.detail(first["id"], "owner")["text"] == "private text"
    for actor in ("another", "admin"):
        with pytest.raises(AiError):
            service.detail(first["id"], actor)
    missing = KnowledgeLifecycle(database, Settings())
    with pytest.raises(AiError) as error:
        missing.detail(first["id"], "admin")
    assert error.value.code != "AI_KNOWLEDGE_ENCRYPTION_UNAVAILABLE"


@pytest.mark.integration
@pytest.mark.parametrize("state", ["DRAFT", "PENDING_REVIEW", "REJECTED", "WITHDRAWN"])
def test_reindex_rejects_unapproved_versions_without_job(database, state):
    service = KnowledgeLifecycle(database, Settings(ai_embedding_index_version="initial"))
    doc = service.create_document(
        actor="creator",
        key="create",
        title="title",
        text="content",
        locale="vi-VN",
        scope="PLATFORM_PUBLIC",
        source_type="PLATFORM_FAQ",
    )["id"]
    expected = 1
    if state != "DRAFT":
        service.submit(
            actor="creator",
            key="submit",
            document_id=doc,
            document_version=1,
            expected_version=expected,
        )
        expected += 1
    if state in ("REJECTED", "WITHDRAWN"):
        service.review(
            actor="reviewer",
            key="review",
            document_id=doc,
            document_version=1,
            expected_version=expected,
            decision="REJECT" if state == "REJECTED" else "APPROVE",
            reason="review reason",
        )
        expected += 1
    if state == "WITHDRAWN":
        service.withdraw(
            actor="creator",
            key="withdraw",
            document_id=doc,
            document_version=1,
            expected_version=expected,
            reason="withdraw",
        )
        expected += 1

    # A new index version ensures an existing job cannot mask a new enqueue.
    service = KnowledgeLifecycle(database, Settings(ai_embedding_index_version="new-index"))
    with pytest.raises(AiError) as error:
        service.reindex(
            actor="creator",
            key="reindex",
            document_id=doc,
            document_version=1,
            expected_version=expected,
        )
    assert error.value.code == "AI_FEATURE_FORBIDDEN"
    with database.connection() as conn:
        assert (
            conn.execute("SELECT version FROM knowledge_documents WHERE id=%s", (doc,)).fetchone()[
                0
            ]
            == expected
        )
        assert (
            conn.execute(
                "SELECT count(*) FROM ingestion_jobs WHERE document_id=%s AND action='INDEX' "
                "AND embedding_version='new-index'",
                (doc,),
            ).fetchone()[0]
            == 0
        )
        with pytest.raises(AiError) as error:
            repository.enqueue(conn, repository.document(conn, doc), 1, "INDEX", "initial", 2)
        assert error.value.code == "AI_FEATURE_FORBIDDEN"


@pytest.fixture
def database():
    dsn = os.getenv("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "be04_" + uuid4().hex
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
def test_approval_activation_withdraw_and_replay(database):
    service = KnowledgeLifecycle(database, Settings(ai_embedding_index_version="test"))
    args = dict(
        actor="creator",
        key="create",
        title="title",
        text="content",
        locale="vi-VN",
        scope="PLATFORM_PUBLIC",
        source_type="PLATFORM_FAQ",
    )
    created = service.create_document(**args)
    assert service.create_document(**args) == created
    with pytest.raises(AiError) as err:
        service.create_document(**{**args, "text": "different"})
    assert err.value.code == "IDEMPOTENCY_CONFLICT"
    doc = created["id"]
    service.submit(
        actor="creator", key="submit", document_id=doc, document_version=1, expected_version=1
    )
    with pytest.raises(AiError):
        service.review(
            actor="creator",
            key="self",
            document_id=doc,
            document_version=1,
            expected_version=2,
            decision="APPROVE",
            reason="review reason",
        )
    service.review(
        actor="reviewer",
        key="review",
        document_id=doc,
        document_version=1,
        expected_version=2,
        decision="APPROVE",
        reason="review reason",
    )
    with pytest.raises(AiError):
        service.activate(
            actor="creator",
            key="activate-fail",
            document_id=doc,
            document_version=1,
            expected_version=3,
            scope_valid=True,
        )
    with database.connection() as conn:
        conn.execute(
            "UPDATE knowledge_document_versions SET index_status='READY' WHERE document_id=%s",
            (doc,),
        )
    service.activate(
        actor="creator",
        key="activate",
        document_id=doc,
        document_version=1,
        expected_version=3,
        scope_valid=True,
    )
    service.withdraw(
        actor="creator",
        key="withdraw",
        document_id=doc,
        document_version=1,
        expected_version=4,
        reason="withdraw",
    )
    with database.connection() as conn:
        assert (
            conn.execute(
                "SELECT active_version FROM knowledge_documents WHERE id=%s", (doc,)
            ).fetchone()[0]
            is None
        )
        assert (
            conn.execute(
                "SELECT count(*) FROM ingestion_jobs WHERE document_id=%s AND action='PURGE'",
                (doc,),
            ).fetchone()[0]
            == 1
        )
        assert (
            conn.execute(
                "SELECT count(*) FROM knowledge_invalidation_outbox WHERE reason='WITHDRAWN'"
            ).fetchone()[0]
            == 1
        )


@pytest.mark.integration
def test_cutover_and_withdraw_rollback(database):
    service = KnowledgeLifecycle(database, Settings(ai_embedding_index_version="v1"))
    doc = service.create_document(
        actor="a",
        key="c",
        title="first",
        text="one",
        locale="vi-VN",
        scope="PLATFORM_PUBLIC",
        source_type="PLATFORM_FAQ",
    )["id"]
    service.create_version(
        actor="a",
        key="v",
        document_id=doc,
        expected_version=1,
        title="second",
        text="two",
        locale="vi-VN",
    )
    for number, expected in ((1, 2), (2, 4)):
        service.submit(
            actor="a",
            key=f"s{number}",
            document_id=doc,
            document_version=number,
            expected_version=expected,
        )
        service.review(
            actor="b",
            key=f"r{number}",
            document_id=doc,
            document_version=number,
            expected_version=expected + 1,
            decision="APPROVE",
            reason="adequate reason",
        )
    with database.connection() as conn:
        conn.execute(
            "UPDATE knowledge_document_versions SET index_status='READY' "
            "WHERE document_id=%s AND document_version=1",
            (doc,),
        )
    service.activate(
        actor="a",
        key="a1",
        document_id=doc,
        document_version=1,
        expected_version=6,
        scope_valid=True,
    )
    with pytest.raises(AiError):
        service.activate(
            actor="a",
            key="bad",
            document_id=doc,
            document_version=2,
            expected_version=7,
            scope_valid=True,
        )
    with database.connection() as conn:
        assert (
            conn.execute(
                "SELECT active_version FROM knowledge_documents WHERE id=%s", (doc,)
            ).fetchone()[0]
            == 1
        )
        conn.execute(
            "UPDATE knowledge_document_versions SET index_status='READY' "
            "WHERE document_id=%s AND document_version=2",
            (doc,),
        )
    service.activate(
        actor="a",
        key="a2",
        document_id=doc,
        document_version=2,
        expected_version=7,
        scope_valid=True,
    )
    with database.connection() as conn:
        conn.execute(
            "CREATE FUNCTION fail_outbox() RETURNS trigger LANGUAGE plpgsql AS $$ "
            "BEGIN RAISE EXCEPTION 'forced failure'; END $$"
        )
        conn.execute(
            "CREATE TRIGGER fail_outbox BEFORE INSERT ON knowledge_invalidation_outbox "
            "FOR EACH ROW EXECUTE FUNCTION fail_outbox()"
        )
    with pytest.raises(psycopg.Error):
        service.withdraw(
            actor="a",
            key="withdraw",
            document_id=doc,
            document_version=2,
            expected_version=8,
            reason="withdraw",
        )
    with database.connection() as conn:
        assert conn.execute(
            "SELECT active_version, version FROM knowledge_documents WHERE id=%s", (doc,)
        ).fetchone() == (2, 8)
        assert (
            conn.execute(
                "SELECT approval_status FROM knowledge_document_versions "
                "WHERE document_id=%s AND document_version=2",
                (doc,),
            ).fetchone()[0]
            == "APPROVED"
        )
        assert (
            conn.execute(
                "SELECT count(*) FROM ingestion_jobs WHERE document_id=%s AND action='PURGE'",
                (doc,),
            ).fetchone()[0]
            == 0
        )


@pytest.mark.integration
def test_private_exemption_self_review_and_limits(database):
    import base64

    from app.config import Secret

    secret = base64.b64encode(b"a" * 32).decode()
    settings = Settings(
        ai_knowledge_encryption_key=Secret(secret),
        ai_knowledge_self_review_enabled=True,
        ai_knowledge_max_sources_per_event=1,
        ai_embedding_index_version="v1",
    )
    service = KnowledgeLifecycle(database, settings)
    event = uuid4()
    data = dict(
        actor="owner",
        key="private",
        title="title",
        text="secret",
        locale="vi-VN",
        scope="EVENT_OWNER_ONLY",
        source_type="EVENT_FAQ",
        event_id=event,
        owner_ref="owner",
    )
    doc = service.create_document(**data)["id"]
    with pytest.raises(AiError):
        service.submit(
            actor="owner", key="denied", document_id=doc, document_version=1, expected_version=1
        )
    service.submit(
        actor="owner",
        key="submit",
        document_id=doc,
        document_version=1,
        expected_version=1,
        ownership_verified=True,
    )
    with database.connection() as conn:
        assert conn.execute(
            "SELECT approval_exemption FROM knowledge_document_versions WHERE document_id=%s",
            (doc,),
        ).fetchone()[0]
        assert (
            conn.execute(
                "SELECT detail->>'exemption' FROM knowledge_audit "
                "WHERE document_id=%s AND action='SUBMIT'",
                (doc,),
            ).fetchone()[0]
            == "OWNER_VERIFIED"
        )
    with pytest.raises(AiError) as error:
        service.create_document(**{**data, "key": "second"})
    assert error.value.details[0]["reason"] == "SOURCE_LIMIT_REACHED"
    public = service.create_document(
        actor="owner",
        key="pub",
        title="title",
        text="text",
        locale="vi-VN",
        scope="PLATFORM_PUBLIC",
        source_type="PLATFORM_FAQ",
    )["id"]
    service.submit(
        actor="owner", key="ps", document_id=public, document_version=1, expected_version=1
    )
    assert service.detail(public, "owner", reviewer=True)["review"]["selfReviewException"]
    service.review(
        actor="owner",
        key="pr",
        document_id=public,
        document_version=1,
        expected_version=2,
        decision="APPROVE",
        reason="adequate reason",
    )
    with database.connection() as conn:
        assert (
            conn.execute(
                "SELECT detail->>'exemption' FROM knowledge_audit "
                "WHERE document_id=%s AND action='REVIEW'",
                (public,),
            ).fetchone()[0]
            == "SELF_REVIEW"
        )
    service.delete(actor="owner", key="delete", document_id=doc, expected_version=2)
    service.delete(actor="owner", key="delete", document_id=doc, expected_version=2)
    with database.connection() as conn:
        assert (
            conn.execute(
                "SELECT count(*) FROM knowledge_invalidation_outbox WHERE reason='DELETED'"
            ).fetchone()[0]
            == 1
        )
        assert (
            conn.execute(
                "SELECT count(*) FROM ingestion_jobs WHERE document_id=%s AND action='PURGE'",
                (doc,),
            ).fetchone()[0]
            == 1
        )
