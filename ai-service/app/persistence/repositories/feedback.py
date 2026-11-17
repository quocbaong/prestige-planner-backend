"""Atomic feedback operations and durable idempotent responses."""

import hashlib
import json
import re
from uuid import UUID, uuid4

from app.core.errors import AiError
from app.persistence.db import transaction
from psycopg_pool import ConnectionPool

_EMAIL = re.compile(r"[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}")
_PHONE = re.compile(r"(?<!\w)\+?\d[\d ()-]{7,}\d(?!\w)")
_TOKEN = re.compile(
    r"(?i)\b(?:bearer\s+\S+|(?:sk|pk|api[_-]?key|token)[_-][A-Za-z0-9._~-]{8,}"
    r"|eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)\b"
)


def redact_comment(comment: str | None) -> str | None:
    if comment is None:
        return None
    for pattern in (_EMAIL, _PHONE, _TOKEN):
        comment = pattern.sub("[REDACTED]", comment)
    return comment


def upsert_feedback(pool: ConnectionPool, actor: str, key: str, body: dict, correlation: str):
    normalized = json.dumps(body, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    digest = hashlib.sha256(normalized.encode()).hexdigest()
    run_id = UUID(body["runId"])
    with transaction(pool) as conn:
        conn.execute("SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))", (actor + ":" + key,))
        run = conn.execute(
            "SELECT requester_ref FROM ai_runs WHERE id = %s FOR UPDATE", (run_id,)
        ).fetchone()
        if not run or run[0] != actor:
            raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
        prior = conn.execute(
            "SELECT request_hash, response_ref FROM ai_idempotency_keys "
            "WHERE actor = %s AND operation = 'feedback' AND key = %s",
            (actor, key),
        ).fetchone()
        if prior:
            if prior[0] != digest:
                raise AiError("IDEMPOTENCY_CONFLICT", 409, "Idempotency key conflict")
            return 200, json.loads(prior[1])

        existing = conn.execute(
            "SELECT id FROM ai_feedback WHERE requester_ref = %s AND run_id = %s",
            (actor, run_id),
        ).fetchone()
        feedback_id = existing[0] if existing else uuid4()
        row = conn.execute(
            "INSERT INTO ai_feedback (id, requester_ref, run_id, rating, reason_code, "
            "comment_redacted, version) VALUES (%s, %s, %s, %s, %s, %s, 1) "
            "ON CONFLICT (requester_ref, run_id) DO UPDATE SET rating = EXCLUDED.rating, "
            "reason_code = EXCLUDED.reason_code, comment_redacted = EXCLUDED.comment_redacted, "
            "version = ai_feedback.version + 1, updated_at = now() "
            "RETURNING id, rating, updated_at, version",
            (feedback_id, actor, run_id, body["rating"], body["reasonCode"],
             redact_comment(body["comment"])),
        ).fetchone()
        if existing:
            conn.execute(
                "INSERT INTO ai_feedback_audit "
                "(id, feedback_id, requester_ref, run_id, action, version, correlation_id) "
                "VALUES (%s, %s, %s, %s, 'UPDATE', %s, %s)",
                (uuid4(), row[0], actor, run_id, row[3], correlation),
            )
        result = {"id": str(row[0]), "runId": str(run_id), "rating": row[1],
                  "updatedAt": row[2].isoformat()}
        conn.execute(
            "INSERT INTO ai_idempotency_keys "
            "(actor, operation, key, request_hash, response_ref, expires_at) "
            "VALUES (%s, 'feedback', %s, %s, %s, now() + interval '7 days')",
            (actor, key, digest, json.dumps(result)),
        )
        return (200 if existing else 201), result
