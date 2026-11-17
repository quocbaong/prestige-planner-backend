"""Encrypted terminal results in ai_result_outbox (Result schema of ai-internal-p0.openapi.json).

Both writers run inside the queue's fenced terminal transaction, after the state change, so the
payload carries the new executionVersion and a failure here rolls the terminal state back. Delivery
to Chat (ai-results) is P2; P1 only persists the encrypted row as PENDING.
"""

from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from psycopg import Connection

from app.orchestration.crypto import ResultCipher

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
         datetime.now(UTC) + timedelta(days=retention_days)),
    )
    # The run no longer counts against the requester's concurrency (the quota row exists only
    # once the run was admitted). A plain UPDATE is safe here: it can only lower the count.
    conn.execute("UPDATE ai_quota_runs SET active = false WHERE run_id = %s", (run_id,))


def write_answer(conn: Connection, cipher: ResultCipher, run_id: UUID, answer: str,
                 retention_days: int) -> None:
    event_id = uuid4()
    payload = _base(conn, run_id, "SUCCEEDED", event_id)
    payload.update(outcome="ANSWERED", answer=answer, citations=[], cards=[],
                   contentAccessRefs=[])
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
