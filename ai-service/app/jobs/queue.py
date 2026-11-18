"""Durable PostgreSQL job ownership and fenced state transitions (API Contract §8.1, §8.2, §8.5).

A claim commits before any work starts and bumps the fencing token. Every later write (heartbeat,
reschedule, release, terminal state, result persistence) only applies while the caller still owns
the lease with the same token, so a worker whose lease expired can never commit after another worker
reclaimed the job. No database transaction is held while the handler talks to the network or a
model.
"""

import logging
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timedelta
from uuid import UUID, uuid4

from app.persistence.db import transaction
from psycopg import Connection
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb

log = logging.getLogger(__name__)

TERMINAL = frozenset({"SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED"})
_ALLOWED = {
    "QUEUED": frozenset({"RUNNING", "CANCELLED", "EXPIRED"}),
    "RUNNING": TERMINAL,
}
# errorCode / retryable for terminal states the queue decides by itself (run status table in the API contract).
CANCELLED = ("CANCELLED", "AI_CANCELLED", False)
EXPIRED = ("EXPIRED", "AI_TIMEOUT", True)
# Runs created by the local smoke command. Only a claim naming the run (the smoke command itself)
# may take one: a regular worker has no context for it and would fail it, e.g. on a retry.
LOCAL_SMOKE_FEATURE = "LOCAL_SMOKE"


def check_transition(current: str, new: str) -> None:
    """QUEUED -> RUNNING -> SUCCEEDED/FAILED/CANCELLED/EXPIRED. Terminal is immutable."""
    if new not in _ALLOWED.get(current, frozenset()):
        raise ValueError(f"Illegal run transition {current} -> {new}")


@dataclass(frozen=True)
class Job:
    run_id: UUID
    fencing_token: int
    execution_attempt: int
    deadline_at: datetime
    correlation_id: str
    provider_retries: int = 0


Write = Callable[[Connection], None]
# on_terminal(conn, run_id, status, error_code, retryable) runs inside the SAME transaction as
# every non-SUCCEEDED terminal transition (finish, cancel/deadline winning at persist, sweep
# expiry), so the executor writes its encrypted outbox row atomically with the terminal state.
OnTerminal = Callable[[Connection, UUID, str, str | None, bool | None], None]


class Queue:
    def __init__(
        self, pool, owner: str, lease_seconds: int = 30, on_terminal: OnTerminal | None = None
    ):
        self.pool, self.owner, self.lease_seconds = pool, owner, lease_seconds
        self.on_terminal = on_terminal

    def claim(self, count: int, run_id: UUID | None = None) -> list[Job]:
        """Claim up to `count` runnable jobs (FOR UPDATE SKIP LOCKED); commits before returning.

        `run_id` restricts the claim to that one run (used by the local smoke command). Without it,
        LOCAL_SMOKE runs are never claimed, so a regular worker cannot steal a smoke run's retry."""
        if count <= 0:
            return []
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute(
                """
                SELECT j.run_id, r.status FROM ai_jobs j JOIN ai_runs r ON r.id = j.run_id
                WHERE r.status IN ('QUEUED', 'RUNNING')
                  AND j.next_attempt_at <= now()
                  AND (j.status = 'QUEUED' OR (j.status = 'RUNNING' AND j.lease_until <= now()))
                  AND CASE WHEN %s::uuid IS NULL THEN r.feature <> %s
                           ELSE j.run_id = %s::uuid END
                ORDER BY j.next_attempt_at, j.created_at
                FOR UPDATE OF j, r SKIP LOCKED LIMIT %s
                """,
                (run_id, LOCAL_SMOKE_FEATURE, run_id, count),
            )
            ids = [(row["run_id"], row["status"]) for row in cur.fetchall()]
            jobs = []
            for claimed, previous_status in ids:
                # executionVersion moves on every state change (QUEUED -> RUNNING), not on reclaim.
                cur.execute(
                    """
                    UPDATE ai_runs SET status = 'RUNNING', updated_at = now(),
                        execution_version = execution_version
                            + CASE WHEN status = 'QUEUED' THEN 1 ELSE 0 END
                    WHERE id = %s AND status IN ('QUEUED', 'RUNNING')
                    RETURNING deadline_at, correlation_id, turn_id, attempt, execution_version,
                              updated_at
                    """,
                    (claimed,),
                )
                run = cur.fetchone()
                if run is None:
                    continue
                if previous_status == "QUEUED":
                    event_id = uuid4()
                    payload = {
                        "schemaVersion": 1, "eventId": str(event_id),
                        "runId": str(claimed), "turnId": str(run["turn_id"]),
                        "attempt": run["attempt"], "executionStatus": "RUNNING",
                        "executionVersion": run["execution_version"],
                        "occurredAt": run["updated_at"].isoformat(),
                        "correlationId": run["correlation_id"],
                    }
                    cur.execute(
                        "INSERT INTO ai_progress_outbox "
                        "(event_id, run_id, execution_version, payload, status) "
                        "VALUES (%s, %s, %s, %s, 'PENDING')",
                        (event_id, claimed, run["execution_version"], Jsonb(payload)),
                    )
                cur.execute(
                    """
                    UPDATE ai_jobs SET status = 'RUNNING', lease_owner = %s,
                        lease_until = now() + (%s * interval '1 second'),
                        fencing_token = fencing_token + 1,
                        execution_attempt = execution_attempt + 1, updated_at = now()
                    WHERE run_id = %s
                    RETURNING fencing_token, execution_attempt, provider_retries
                    """,
                    (self.owner, self.lease_seconds, claimed),
                )
                row = cur.fetchone()
                jobs.append(
                    Job(
                        claimed,
                        row["fencing_token"],
                        row["execution_attempt"],
                        run["deadline_at"],
                        run["correlation_id"],
                        row["provider_retries"],
                    )
                )
            return jobs

    def heartbeat(self, job: Job) -> bool:
        """Extend the lease only while this worker still owns it with the same token."""
        with transaction(self.pool) as conn:
            result = conn.execute(
                """
                UPDATE ai_jobs
                SET lease_until = now() + (%s * interval '1 second'), updated_at = now()
                WHERE run_id = %s AND status = 'RUNNING' AND lease_owner = %s
                  AND fencing_token = %s AND lease_until > now()
                """,
                (self.lease_seconds, job.run_id, self.owner, job.fencing_token),
            )
            return result.rowcount == 1

    def state(self, job: Job) -> str:
        """RUNNING, CANCELLED (flag set), EXPIRED (deadline passed) or STALE (lease lost)."""
        with transaction(self.pool) as conn:
            row = conn.execute(
                """
                SELECT r.cancel_requested_at, r.deadline_at <= now(),
                       j.status, j.fencing_token, j.lease_owner, j.lease_until > now()
                FROM ai_jobs j JOIN ai_runs r ON r.id = j.run_id WHERE j.run_id = %s
                """,
                (job.run_id,),
            ).fetchone()
        if (
            not row
            or row[2] != "RUNNING"
            or row[3] != job.fencing_token
            or row[4] != self.owner
            or not row[5]
        ):
            return "STALE"
        if row[0] is not None:
            return "CANCELLED"
        return "EXPIRED" if row[1] else "RUNNING"

    def complete(self, job: Job, write: Write | None = None) -> str | None:
        """Persist the result and mark the run SUCCEEDED in ONE fenced transaction.

        Cancellation and deadline are checked under the row lock right before persisting: if
        either applies, `write` is not called and the run ends CANCELLED/EXPIRED instead.
        Returns the terminal status, or None when this worker no longer owns the job (stale:
        nothing is written).
        """
        return self._terminate(job, "SUCCEEDED", None, None, write)

    def finish(
        self, job: Job, status: str, error_code: str | None = None, retryable: bool | None = None
    ) -> bool:
        """Move an owned RUNNING job to a terminal state without a result. False when stale."""
        if status not in TERMINAL:
            raise ValueError("Invalid terminal status")
        return self._terminate(job, status, error_code, retryable, None) is not None

    def _terminate(
        self,
        job: Job,
        status: str,
        error_code: str | None,
        retryable: bool | None,
        write: Write | None,
    ) -> str | None:
        with transaction(self.pool) as conn:
            row = conn.execute(
                """
                SELECT r.status, r.cancel_requested_at, r.deadline_at <= now()
                FROM ai_jobs j JOIN ai_runs r ON r.id = j.run_id
                WHERE j.run_id = %s AND j.status = 'RUNNING' AND j.lease_owner = %s
                  AND j.fencing_token = %s AND j.lease_until > now()
                FOR UPDATE OF j, r
                """,
                (job.run_id, self.owner, job.fencing_token),
            ).fetchone()
            if not row or row[0] != "RUNNING":
                log.info(
                    "stale job ignored run_id=%s job_id=%s correlationId=%s",
                    job.run_id,
                    job.run_id,
                    job.correlation_id,
                )
                return None
            if row[1] is not None:
                status, error_code, retryable = CANCELLED
            elif row[2]:
                status, error_code, retryable = EXPIRED
            check_transition(row[0], status)
            conn.execute(
                "UPDATE ai_runs SET status = %s, error_code = %s, retryable = %s, "
                "execution_version = execution_version + 1, updated_at = now() "
                "WHERE id = %s AND status = 'RUNNING'",
                (status, error_code, retryable, job.run_id),
            )
            conn.execute(
                "UPDATE ai_jobs SET status = %s, lease_owner = NULL, lease_until = NULL, "
                "updated_at = now() WHERE run_id = %s",
                (status, job.run_id),
            )
            # The result/outbox writers run after the state change, in the same transaction, so
            # they see the new executionVersion; raising rolls the terminal state back too.
            if status == "SUCCEEDED":
                if write is not None:
                    write(conn)
            elif self.on_terminal is not None:
                self.on_terminal(conn, job.run_id, status, error_code, retryable)
            return status

    def reschedule(self, job: Job, delay: timedelta, *, provider_retry: bool = True) -> bool:
        """Requeue an owned job after `delay`, only if that stays before the deadline."""
        with transaction(self.pool) as conn:
            result = conn.execute(
                """
                UPDATE ai_jobs j SET status = 'QUEUED', lease_owner = NULL, lease_until = NULL,
                    next_attempt_at = now() + %s, provider_retries = provider_retries + %s,
                    updated_at = now()
                FROM ai_runs r WHERE j.run_id = %s AND r.id = j.run_id AND r.status = 'RUNNING'
                  AND r.cancel_requested_at IS NULL AND r.deadline_at > now() + %s
                  AND j.status = 'RUNNING' AND j.lease_owner = %s AND j.fencing_token = %s
                  AND j.lease_until > now()
                """,
                (delay, int(provider_retry), job.run_id, delay, self.owner, job.fencing_token),
            )
            return result.rowcount == 1

    def release(self, job: Job) -> bool:
        """Give an unfinished job back (shutdown); bumps the token so this worker cannot commit."""
        with transaction(self.pool) as conn:
            result = conn.execute(
                """
                UPDATE ai_jobs SET status = 'QUEUED', lease_owner = NULL, lease_until = NULL,
                    fencing_token = fencing_token + 1, updated_at = now()
                WHERE run_id = %s AND status = 'RUNNING' AND lease_owner = %s AND fencing_token = %s
                """,
                (job.run_id, self.owner, job.fencing_token),
            )
            return result.rowcount == 1

    def capacity(self, capacity: int, in_flight: int) -> None:
        """Worker heartbeat/capacity row read by readiness."""
        with transaction(self.pool) as conn:
            conn.execute(
                """
                INSERT INTO ai_worker_capacity (worker_id, heartbeat_at, capacity, in_flight)
                VALUES (%s, now(), %s, %s) ON CONFLICT (worker_id) DO UPDATE
                SET heartbeat_at = excluded.heartbeat_at, capacity = excluded.capacity,
                    in_flight = excluded.in_flight
                """,
                (self.owner, capacity, in_flight),
            )
