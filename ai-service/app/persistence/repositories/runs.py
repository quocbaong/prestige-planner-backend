"""Durable dispatch and cancellation transactions."""

import json

from app.core.errors import AiError
from app.persistence.db import transaction
from app.persistence.repositories.idempotency import lock_and_find, record, request_hash
from psycopg.types.json import Jsonb

TERMINAL = {"SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED"}


def authorization_ref(pool, run_id):
    with transaction(pool) as conn:
        row = conn.execute(
            "SELECT authorization_ref FROM ai_runs WHERE id = %s", (run_id,)
        ).fetchone()
    return row[0] if row else None


def dispatch(pool, actor: str, key: str, body: dict, settings=None):
    if settings is None:
        from app.config import Settings
        settings = Settings.from_environment()
    digest = request_hash(body)
    with transaction(pool) as conn:
        prior = lock_and_find(conn, actor, "dispatch", key, digest)
        if prior:
            return 200, json.loads(prior[1])
        # Serialize admissions across all service callers, including concurrent distinct keys.
        conn.execute("SELECT pg_advisory_xact_lock(hashtextextended('ai-queue-admission', 0))")
        capacity = settings.ai_max_queue_depth
        pending = conn.execute(
            "SELECT count(*) FROM ai_jobs WHERE status IN ('QUEUED', 'RUNNING')"
        ).fetchone()[0]
        if pending >= capacity:
            raise AiError("AI_QUEUE_FULL", 503, "AI queue is full")
        existing = conn.execute("SELECT 1 FROM ai_runs WHERE id = %s", (body["runId"],)).fetchone()
        if existing:
            raise AiError("IDEMPOTENCY_CONFLICT", 409, "Run already exists")
        conn.execute(
            "INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, "
            "source_service, operation_key, attempt, requester_ref, organization_ref, feature, "
            "authorization_mode, authorization_ref, status, execution_version, deadline_at, "
            "correlation_id, context_refs, causation_id, prompt_config_ref) "
            "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'QUEUED',1,%s,%s,%s,%s,%s)",
            (body["runId"], body["turnId"], body["conversationId"], body["sourceMessageId"],
             actor, key, body["attempt"], body["requesterRef"], body.get("organizationRef"),
             body["feature"], body["authorizationMode"], body["authorizationRef"],
             body["deadlineAt"], body["correlationId"], Jsonb(body["contextRefs"]),
             body["causationId"], body["promptConfigRef"]),
        )
        conn.execute("INSERT INTO ai_jobs (run_id, status) VALUES (%s, 'QUEUED')", (body["runId"],))
        result = {"runId": body["runId"], "status": "QUEUED", "version": 1}
        record(conn, actor, "dispatch", key, digest, json.dumps(result))
        return 202, result


def _state(conn, run_id):
    row = conn.execute(
        "SELECT r.id, r.status, r.execution_version, "
        "COALESCE((SELECT COALESCE(o.delivery_status, CASE WHEN o.status = 'FAILED' "
        "THEN 'FAILED' ELSE 'PENDING' END) FROM ai_result_outbox o "
        "WHERE o.run_id = r.id ORDER BY o.created_at DESC LIMIT 1), 'PENDING') "
        "FROM ai_runs r WHERE r.id = %s", (run_id,)
    ).fetchone()
    if not row:
        raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    return {"runId": str(row[0]), "executionStatus": row[1],
            "executionVersion": row[2], "deliveryStatus": row[3]}


def get_run(pool, run_id):
    with transaction(pool) as conn:
        return _state(conn, run_id)


def ack(pool, actor: str, key: str, run_id, body: dict, settings):
    digest = request_hash({"runId": str(run_id), "body": body})
    with transaction(pool) as conn:
        prior = lock_and_find(conn, actor, "ack", key, digest)
        row = conn.execute(
            "SELECT acked_at, ack_ref, delivery_status FROM ai_result_outbox "
            "WHERE event_id = %s AND run_id = %s FOR UPDATE",
            (body["resultEventId"], run_id),
        ).fetchone()
        if not row:
            raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
        if prior:
            return json.loads(prior[1])
        if row[0] is not None:
            if (row[1], row[2]) != (body["messageId"], body["deliveryStatus"]):
                raise AiError("IDEMPOTENCY_CONFLICT", 409, "Result already acknowledged")
        else:
            conn.execute(
                "UPDATE ai_result_outbox SET acked_at = now(), ack_ref = %s, "
                "delivery_status = %s, purge_at = now() + %s * interval '1 hour', "
                "status = 'DELIVERED', updated_at = now() WHERE event_id = %s",
                (body["messageId"], body["deliveryStatus"],
                 settings.ai_result_after_ack_retention_hours, body["resultEventId"]),
            )
        result = {"resultEventId": body["resultEventId"], "deliveryStatus": body["deliveryStatus"]}
        record(conn, actor, "ack", key, digest, json.dumps(result))
        return result


def cancel(pool, actor: str, key: str, run_id, body: dict):
    operation = "cancel"
    digest = request_hash({"runId": str(run_id), "body": body})
    with transaction(pool) as conn:
        prior = lock_and_find(conn, actor, operation, key, digest)
        # Lock in the worker's order (job then run) to avoid deadlocks.
        conn.execute("SELECT run_id FROM ai_jobs WHERE run_id = %s FOR UPDATE", (run_id,))
        conn.execute("SELECT id FROM ai_runs WHERE id = %s FOR UPDATE", (run_id,))
        state = _state(conn, run_id)
        if prior:
            return state
        if state["executionStatus"] not in TERMINAL:
            if state["executionVersion"] != body["expectedVersion"]:
                raise AiError("VERSION_CONFLICT", 409, "Version conflict")
            if state["executionStatus"] == "QUEUED":
                conn.execute(
                    "UPDATE ai_runs SET status = 'CANCELLED', error_code = 'AI_CANCELLED', "
                    "retryable = false, cancel_requested_at = now(), "
                    "execution_version = execution_version + 1, updated_at = now() "
                    "WHERE id = %s", (run_id,)
                )
                conn.execute("UPDATE ai_jobs SET status = 'CANCELLED', updated_at = now() "
                             "WHERE run_id = %s", (run_id,))
            else:
                conn.execute(
                    "UPDATE ai_runs SET cancel_requested_at = now(), "
                    "execution_version = execution_version + 1, updated_at = now() "
                    "WHERE id = %s AND cancel_requested_at IS NULL", (run_id,)
                )
        record(conn, actor, operation, key, digest, str(run_id))
        return _state(conn, run_id)
