"""Encrypted terminal results in ai_result_outbox (Result schema of ai-internal.openapi.json).

Both writers run inside the queue's fenced terminal transaction, after the state change, so the
payload carries the new executionVersion and a failure here rolls the terminal state back.
"""

from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from psycopg import Connection

from app.orchestration.crypto import ResultCipher
from app.providers.errors import PermanentProviderError

_RUN = """
    SELECT turn_id, attempt, correlation_id, source_message_id, causation_id, execution_version
    FROM ai_runs WHERE id = %s
"""


def _base(conn: Connection, run_id: UUID, status: str, event_id: UUID) -> dict:
    turn_id, attempt, correlation_id, source_message_id, causation_id, version = conn.execute(
        _RUN, (run_id,)
    ).fetchone()
    return {
        "schemaVersion": 1,
        "eventId": str(event_id),
        "runId": str(run_id),
        "turnId": str(turn_id),
        "attempt": attempt,
        "correlationId": correlation_id,
        "sourceMessageId": str(source_message_id),
        "status": status,
        "completedAt": datetime.now(UTC).isoformat().replace("+00:00", "Z"),
        "version": version,
        # Required by the schema; runs created before migration 004 have no causation id.
        "causationId": causation_id or str(run_id),
    }


def _insert(conn: Connection, cipher: ResultCipher, run_id: UUID, event_id: UUID,
            payload: dict, retention_days: int) -> None:
    conn.execute(
        "INSERT INTO ai_result_outbox (event_id, run_id, encrypted_payload, status, purge_at) "
        "VALUES (%s, %s, %s, 'PENDING', %s)",
        (event_id, run_id, cipher.encrypt(run_id, payload),
         datetime.now(UTC) + timedelta(days=min(retention_days, 7))),
    )
    # The run no longer counts against the requester's concurrency (the quota row exists only
    # once the run was admitted). A plain UPDATE is safe here: it can only lower the count.
    conn.execute("UPDATE ai_quota_runs SET active = false WHERE run_id = %s", (run_id,))


def validate_cards(cards):
    routes = {"EVENT_DETAILS": {"eventId"}, "ORDER_DETAILS": {"registrationId"},
              "MY_TICKETS": {"registrationId", "ticketId"}}
    if not isinstance(cards, list) or len(cards) > 10:
        raise ValueError("Invalid cards")
    for card in cards:
        if not isinstance(card, dict) or card.get("routeKey") not in routes:
            raise ValueError("Invalid cards")
        params = card.get("routeParams")
        if (not isinstance(params, dict) or set(params) != routes[card["routeKey"]]
                or any(not isinstance(value, str) or not value or len(value) > 64
                       or not value.replace("-", "").isalnum() or not value.isascii()
                       for value in params.values())):
            raise ValueError("Invalid cards")


def write_answer(conn: Connection, cipher: ResultCipher, run_id: UUID, answer: str,
                 retention_days: int, outcome: str, citations: list, content_access_refs: list,
                 chunks: list, embedding_version: str, embedding_model: str,
                 cards: list | None = None) -> None:
    validate_cards([] if cards is None else cards)
    for citation, chunk in zip(citations, chunks, strict=True):
        chunk_id, document_id, version, _, _, scope, event_id, _ = chunk
        row = conn.execute(
            "SELECT d.id FROM knowledge_documents d JOIN knowledge_document_versions v "
            "ON v.document_id=d.id AND v.document_version=d.active_version "
            "JOIN knowledge_chunks c ON c.document_id=v.document_id "
            "AND c.document_version=v.document_version WHERE d.id=%s AND c.id=%s "
            "AND v.document_version=%s AND d.deleted_at IS NULL "
            "AND v.approval_status='APPROVED' AND v.index_status='READY' "
            "AND v.withdrawn_at IS NULL AND (v.effective_from IS NULL OR v.effective_from<=now()) "
            "AND (v.effective_to IS NULL OR now()<v.effective_to) "
            "AND d.scope=%s AND c.scope=d.scope AND d.event_id IS NOT DISTINCT FROM %s "
            "AND c.content IS NOT NULL AND c.embedding_provider='gemini' "
            "AND c.embedding_dim=768 AND c.embedding_version=%s AND c.embedding_model=%s "
            "FOR SHARE OF d,v,c", (document_id, chunk_id, version, scope, event_id,
                                   embedding_version, embedding_model),
        ).fetchone()
        if not row or scope not in {"PLATFORM_PUBLIC", "EVENT_PUBLIC"}:
            raise PermanentProviderError("AI_CONTEXT_REVOKED")
        conn.execute(
            "INSERT INTO ai_citations (id,run_id,chunk_id,document_id,document_version,"
            "title,source_type,scope,event_id) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
            (UUID(citation["id"]), run_id, chunk_id, document_id, version,
             citation["title"], citation["sourceType"], scope, event_id),
        )
    event_id = uuid4()
    payload = _base(conn, run_id, "SUCCEEDED", event_id)
    payload.update(outcome=outcome, answer=answer, citations=citations, cards=cards or [],
                   contentAccessRefs=content_access_refs)
    _insert(conn, cipher, run_id, event_id, payload, retention_days)


def terminal_writer(cipher: ResultCipher, retention_days: int):
    """The queue's `on_terminal` hook: one encrypted error row per non-SUCCEEDED terminal state."""

    def on_terminal(conn: Connection, run_id: UUID, status: str, error_code: str | None,
                    retryable: bool | None) -> None:
        event_id = uuid4()
        payload = _base(conn, run_id, status, event_id)
        payload.update(errorCode=error_code or "AI_PROVIDER_UNAVAILABLE",
                       retryable=bool(retryable))
        _insert(conn, cipher, run_id, event_id, payload, retention_days)

    return on_terminal
