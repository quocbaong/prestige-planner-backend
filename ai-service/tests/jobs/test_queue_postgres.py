"""Real PostgreSQL queue: SKIP LOCKED claims, fenced lease reclaim, sweep. Needs AI_DB_TEST_DSN."""

import os
import threading
from datetime import timedelta
from uuid import uuid4

import psycopg
import pytest
from app.jobs.queue import LOCAL_SMOKE_FEATURE, Queue
from app.jobs.sweeper import sweep
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from psycopg import sql
from psycopg_pool import ConnectionPool

pytestmark = pytest.mark.integration


@pytest.fixture
def pool():
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "ai_jobs_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            created = ConnectionPool(
                dsn,
                min_size=1,
                max_size=6,
                open=False,
                kwargs={"options": f"-c search_path={schema}"},
            )
            created.open(wait=True)
            try:
                yield created
            finally:
                created.close()
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


def add_run(pool, deadline_seconds: int = 90) -> str:
    run_id = uuid4()
    with pool.connection() as conn:
        conn.execute(
            """
            INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, source_service,
                operation_key, attempt, requester_ref, feature, authorization_mode, status,
                deadline_at, correlation_id)
            VALUES (%s, %s, %s, %s, 'chat-service', %s, 1, 'user-ref', 'CHAT', 'USER', 'QUEUED',
                now() + (%s * interval '1 second'), %s)
            """,
            (run_id, uuid4(), uuid4(), uuid4(), str(run_id), deadline_seconds, f"corr-{run_id}"),
        )
        conn.execute("INSERT INTO ai_jobs (run_id, status) VALUES (%s, 'QUEUED')", (run_id,))
    return run_id


def row(pool, run_id):
    with pool.connection() as conn:
        return conn.execute(
            """
            SELECT r.status, r.error_code, j.status, j.fencing_token, j.lease_owner
            FROM ai_runs r JOIN ai_jobs j ON j.run_id = r.id WHERE r.id = %s
            """,
            (run_id,),
        ).fetchone()


def test_concurrent_claimers_never_get_the_same_job(pool):
    ids = {add_run(pool) for _ in range(40)}
    claimed = {"a": [], "b": []}
    barrier = threading.Barrier(2)

    def drain(owner):
        queue = Queue(pool, owner)
        barrier.wait()
        while jobs := queue.claim(2):
            claimed[owner].extend(job.run_id for job in jobs)

    threads = [threading.Thread(target=drain, args=(owner,)) for owner in claimed]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    everything = claimed["a"] + claimed["b"]
    assert len(everything) == len(set(everything)) == len(ids)


def test_expired_lease_is_reclaimed_and_the_late_worker_commits_nothing(pool):
    run_id = add_run(pool)
    first, second = Queue(pool, "worker-1", lease_seconds=1), Queue(pool, "worker-2")
    [old] = first.claim(1)
    with pool.connection() as conn:  # lease runs out without waiting
        conn.execute("UPDATE ai_jobs SET lease_until = now() - interval '1 second'")
    [new] = second.claim(1)
    assert new.fencing_token > old.fencing_token and new.execution_attempt == 2

    written = []
    assert first.complete(old, lambda conn: written.append(conn)) is None
    assert first.heartbeat(old) is False
    assert first.finish(old, "FAILED", "AI_PROVIDER_UNAVAILABLE", True) is False
    assert first.release(old) is False
    assert written == [] and row(pool, run_id)[:3] == ("RUNNING", None, "RUNNING")

    assert second.complete(new, lambda conn: written.append(conn)) == "SUCCEEDED"
    assert len(written) == 1
    assert row(pool, run_id)[:3] == ("SUCCEEDED", None, "SUCCEEDED")
    assert second.finish(new, "FAILED", "AI_PROVIDER_UNAVAILABLE", True) is False  # terminal stays


def test_cancel_flag_wins_at_persist_and_reschedule_respects_deadline(pool):
    cancelled, short = add_run(pool), add_run(pool, deadline_seconds=2)
    queue = Queue(pool, "w")
    jobs = {job.run_id: job for job in queue.claim(2)}
    with pool.connection() as conn:
        conn.execute("UPDATE ai_runs SET cancel_requested_at = now() WHERE id = %s", (cancelled,))
    assert queue.state(jobs[cancelled]) == "CANCELLED"
    assert queue.complete(jobs[cancelled], lambda conn: pytest.fail("must not persist")) == (
        "CANCELLED"
    )
    assert row(pool, cancelled)[:2] == ("CANCELLED", "AI_CANCELLED")
    assert queue.reschedule(jobs[short], timedelta(seconds=5)) is False
    assert queue.reschedule(jobs[short], timedelta(milliseconds=10)) is True
    assert row(pool, short)[2:] == ("QUEUED", jobs[short].fencing_token, None)


def test_sweep_expires_overdue_runs_and_requeues_dead_leases(pool):
    overdue, dead = add_run(pool), add_run(pool)
    [job_a, job_b] = Queue(pool, "crashed").claim(2)
    with pool.connection() as conn:
        conn.execute(
            "UPDATE ai_runs SET deadline_at = now() - interval '1 second' WHERE id = %s", (overdue,)
        )
        conn.execute(
            "UPDATE ai_jobs SET lease_until = now() - interval '1 second' WHERE run_id = %s",
            (dead,),
        )
    sweep(pool)
    assert row(pool, overdue)[:3] == ("EXPIRED", "AI_TIMEOUT", "EXPIRED")
    status, _, job_status, token, owner = row(pool, dead)
    tokens = {job_a.run_id: job_a.fencing_token, job_b.run_id: job_b.fencing_token}
    assert (status, job_status, owner) == ("RUNNING", "QUEUED", None) and token > tokens[dead]


def test_on_terminal_runs_in_the_terminal_transaction(pool):
    run_id = add_run(pool)

    def boom(conn, *_):
        conn.execute("SELECT 1")
        raise RuntimeError("outbox write failed")

    failing = Queue(pool, "w", on_terminal=boom)
    [job] = failing.claim(1)
    with pytest.raises(RuntimeError):
        failing.finish(job, "FAILED", "AI_PROVIDER_UNAVAILABLE", True)
    assert row(pool, run_id)[:3] == ("RUNNING", None, "RUNNING")  # rolled back with the hook

    seen = []
    queue = Queue(
        pool,
        "w",
        on_terminal=lambda conn, *args: seen.append(
            (
                args,
                conn.execute("SELECT status FROM ai_runs WHERE id = %s", (args[0],)).fetchone()[0],
            )
        ),
    )
    assert queue.finish(job, "FAILED", "AI_PROVIDER_UNAVAILABLE", True) is True
    assert seen == [((run_id, "FAILED", "AI_PROVIDER_UNAVAILABLE", True), "FAILED")]


def test_sweep_calls_on_terminal_for_each_expired_run(pool):
    overdue, fine = add_run(pool), add_run(pool)
    with pool.connection() as conn:
        conn.execute(
            "UPDATE ai_runs SET deadline_at = now() - interval '1 second' WHERE id = %s", (overdue,)
        )
    seen = []
    sweep(pool, lambda conn, *args: seen.append(args))
    assert seen == [(overdue, "EXPIRED", "AI_TIMEOUT", True)]
    assert row(pool, fine)[0] == "QUEUED"


def test_regular_claim_never_takes_a_local_smoke_run(pool):
    """A smoke run, even when requeued for a retry, is claimable only by naming it."""
    smoke, regular = add_run(pool), add_run(pool)
    with pool.connection() as conn:
        conn.execute("UPDATE ai_runs SET feature = %s WHERE id = %s", (LOCAL_SMOKE_FEATURE, smoke))
    worker = Queue(pool, "worker")
    assert [job.run_id for job in worker.claim(5)] == [regular]
    smoke_queue = Queue(pool, "smoke")
    [job] = smoke_queue.claim(1, smoke)
    assert job.run_id == smoke
    assert smoke_queue.reschedule(job, timedelta(milliseconds=10)) is True  # back to QUEUED
    with pool.connection() as conn:
        conn.execute("UPDATE ai_jobs SET next_attempt_at = now() WHERE run_id = %s", (smoke,))
    assert worker.claim(5) == []
    assert [job.run_id for job in smoke_queue.claim(1, smoke)] == [smoke]
