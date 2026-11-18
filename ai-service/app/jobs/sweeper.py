"""Reclaim leases and expire stale work and reservations."""

from app.jobs.queue import EXPIRED, OnTerminal
from app.persistence.db import serializable, transaction
from app.usage.budget import release_expired


def sweep(pool, on_terminal: OnTerminal | None = None) -> None:
    """Expire runs past their deadline (calling `on_terminal` for each, in the same transaction),
    requeue jobs whose lease ran out (bumping the fencing token), then release budget
    reservations past their expiry through the budget module."""
    status, error_code, retryable = EXPIRED
    with transaction(pool) as conn:
        expired = [
            row[0]
            for row in conn.execute(
                """UPDATE ai_runs SET status=%s, error_code=%s, retryable=%s,
                execution_version=execution_version+1, updated_at=now()
                WHERE status IN ('QUEUED','RUNNING') AND deadline_at <= now() RETURNING id""",
                (status, error_code, retryable),
            ).fetchall()
        ]
        if expired:
            conn.execute(
                """UPDATE ai_jobs SET status=%s, lease_owner=NULL, lease_until=NULL,
                fencing_token=fencing_token+1, updated_at=now()
                WHERE run_id = ANY(%s) AND status IN ('QUEUED','RUNNING')""",
                (status, expired),
            )
            if on_terminal is not None:
                for run_id in expired:
                    on_terminal(conn, run_id, status, error_code, retryable)
        conn.execute("""UPDATE ai_jobs SET status='QUEUED', lease_owner=NULL, lease_until=NULL,
            fencing_token=fencing_token+1, updated_at=now()
            WHERE status='RUNNING' AND lease_until <= now()""")
        conn.execute("""UPDATE ai_result_outbox SET encrypted_payload = ''::bytea,
            updated_at = now() WHERE acked_at IS NOT NULL AND purge_at <= now()
            AND octet_length(encrypted_payload) > 0""")
    serializable(pool, release_expired)
