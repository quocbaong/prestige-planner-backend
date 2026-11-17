"""Transaction-scoped idempotency for internal operations."""

import hashlib
import json

from app.core.errors import AiError


def request_hash(body: dict) -> str:
    value = json.dumps(body, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(value.encode()).hexdigest()


def lock_and_find(conn, actor: str, operation: str, key: str, digest: str):
    conn.execute("SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                 (json.dumps([actor, operation, key]),))
    row = conn.execute(
        "SELECT request_hash, response_ref FROM ai_idempotency_keys "
        "WHERE actor = %s AND operation = %s AND key = %s", (actor, operation, key)
    ).fetchone()
    if row and row[0] != digest:
        raise AiError("IDEMPOTENCY_CONFLICT", 409, "Idempotency key conflict")
    return row


def record(conn, actor: str, operation: str, key: str, digest: str, response: str):
    conn.execute(
        "INSERT INTO ai_idempotency_keys "
        "(actor, operation, key, request_hash, response_ref, expires_at) "
        "VALUES (%s, %s, %s, %s, %s, now() + interval '7 days')",
        (actor, operation, key, digest, response),
    )
