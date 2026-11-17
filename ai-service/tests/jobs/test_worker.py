"""Worker behaviour on the in-memory queue: retries, deadline, cancel, shutdown, logging."""

import asyncio
import logging

from app.jobs import worker as worker_module
from app.jobs.worker import Worker
from app.providers.errors import PermanentProviderError, TransientProviderError

PROMPT = "PRIVATE PROMPT: what is my ticket QR?"


def make_worker(store, handler, owner="w", **kwargs):
    kwargs.setdefault("heartbeat", 3600)
    return Worker(store.queue(owner), handler, clock=store.clock, rng=lambda: 0.0, **kwargs)


def test_transient_failure_is_retried_twice_with_increasing_delays_then_fails(store, clock):
    run_id = store.add(deadline_in=90)
    calls, delays = [], []

    async def handler(ctx):
        calls.append(ctx.job.execution_attempt)
        raise TransientProviderError("AI_PROVIDER_UNAVAILABLE")

    worker = make_worker(store, handler)

    async def scenario():
        for _ in range(3):
            [job] = worker.queue.claim(1)
            await worker.execute(job)
            row = store.rows[run_id]
            if row.status == "QUEUED":
                delays.append((row.next_attempt_at - clock()).total_seconds())
                clock.advance(delays[-1])

    asyncio.run(scenario())
    row = store.rows[run_id]
    assert calls == [1, 2, 3]
    assert delays[0] < delays[1]
    assert (row.run_status, row.error_code, row.retryable) == (
        "FAILED",
        "AI_PROVIDER_UNAVAILABLE",
        True,
    )


def test_timeout_after_retries_ends_failed_ai_timeout(store, clock):
    run_id = store.add(deadline_in=90)

    async def handler(ctx):
        raise TransientProviderError("AI_TIMEOUT")

    worker = make_worker(store, handler)

    async def scenario():
        while store.rows[run_id].run_status == "RUNNING" or store.rows[run_id].status == "QUEUED":
            jobs = worker.queue.claim(1)
            if not jobs:
                clock.advance(10)
                continue
            await worker.execute(jobs[0])

    asyncio.run(scenario())
    row = store.rows[run_id]
    assert (row.run_status, row.error_code, row.retryable, row.execution_attempt) == (
        "FAILED",
        "AI_TIMEOUT",
        True,
        3,
    )


def test_permanent_failure_is_not_retried(store):
    run_id = store.add()

    async def handler(ctx):
        raise PermanentProviderError("AI_OUTPUT_INVALID")

    worker = make_worker(store, handler)
    asyncio.run(worker.execute(worker.queue.claim(1)[0]))
    row = store.rows[run_id]
    assert (row.run_status, row.error_code, row.retryable, row.execution_attempt) == (
        "FAILED",
        "AI_OUTPUT_INVALID",
        False,
        1,
    )


def test_retry_that_would_pass_the_deadline_fails_instead(store):
    run_id = store.add(deadline_in=1.2)  # first backoff is 1 s, plus nothing left for the call

    async def handler(ctx):
        raise TransientProviderError("AI_PROVIDER_UNAVAILABLE", retry_after=5)

    worker = make_worker(store, handler)
    asyncio.run(worker.execute(worker.queue.claim(1)[0]))
    assert store.rows[run_id].run_status == "FAILED"


def test_job_past_its_deadline_expires_without_calling_the_handler(store, clock):
    run_id = store.add(deadline_in=5)
    called = []

    async def handler(ctx):
        called.append(ctx.job.run_id)

    worker = make_worker(store, handler)
    [job] = worker.queue.claim(1)
    clock.advance(6)
    asyncio.run(worker.execute(job))
    row = store.rows[run_id]
    assert called == []
    assert (row.run_status, row.error_code, row.retryable) == ("EXPIRED", "AI_TIMEOUT", True)


def test_cancellation_is_checked_between_steps(store):
    run_id = store.add()
    steps = []

    async def handler(ctx):
        steps.append("step-1")
        store.cancel(run_id)
        await ctx.checkpoint()
        steps.append("step-2")

    worker = make_worker(store, handler)
    asyncio.run(worker.execute(worker.queue.claim(1)[0]))
    row = store.rows[run_id]
    assert steps == ["step-1"]
    assert (row.run_status, row.error_code, row.retryable) == ("CANCELLED", "AI_CANCELLED", False)


def test_successful_handler_persists_its_result_through_the_fenced_complete(store):
    run_id = store.add()

    async def handler(ctx):
        await ctx.checkpoint()
        await ctx.complete(lambda results: results.append("result-ref"))

    worker = make_worker(store, handler)
    asyncio.run(worker.execute(worker.queue.claim(1)[0]))
    row = store.rows[run_id]
    assert row.run_status == "SUCCEEDED" and row.results == ["result-ref"]


def test_sigterm_stops_claiming_and_releases_unfinished_leases(store):
    slow, finishing = store.add(), store.add()
    started, release_finishing = asyncio.Event(), asyncio.Event()
    handled = []

    async def handler(ctx):
        handled.append(ctx.job.run_id)
        if ctx.job.run_id == finishing:
            await release_finishing.wait()
            await ctx.complete()
            return
        started.set()
        await asyncio.sleep(3600)  # never finishes inside the grace period

    worker = make_worker(store, handler, grace=0.2, poll_interval=0.01)

    async def scenario():
        task = asyncio.create_task(worker.run())
        await asyncio.wait_for(started.wait(), 5)
        worker.stop()  # what the SIGTERM handler does
        racer = store.add()  # may be caught by a claim already in flight when the signal arrived
        release_finishing.set()
        await asyncio.sleep(0.05)  # the loop has observed the stop by now
        claims_after_stop = len(store.claims)
        late = store.add()
        await asyncio.wait_for(task, 5)
        return racer, late, claims_after_stop

    racer, late, claims_after_stop = asyncio.run(scenario())
    assert len(store.claims) == claims_after_stop  # no claim starts once the stop is observed
    assert store.rows[late].execution_attempt == 0 and store.rows[late].status == "QUEUED"
    assert (
        racer not in handled and late not in handled
    )  # a job claimed during the signal never runs
    assert (store.rows[racer].status, store.rows[racer].lease_owner) == ("QUEUED", None)
    assert (
        store.rows[finishing].run_status == "SUCCEEDED"
    )  # in-flight job finished in the grace period
    slow_row = store.rows[slow]
    assert (slow_row.status, slow_row.lease_owner, slow_row.fencing_token) == ("QUEUED", None, 2)
    assert store.capacity_rows["w"] == (0, 0)


def test_main_exits_zero_after_shutdown(monkeypatch):
    async def fake_serve(handler=None):
        return None

    monkeypatch.setattr(worker_module, "serve", fake_serve)
    assert worker_module.main() == 0


def test_worker_logs_ids_and_correlation_only(store, caplog):
    crash = store.add(correlation_id="corr-crash")
    store.add(correlation_id="corr-retry")

    async def handler(ctx):
        if ctx.job.run_id == crash:
            raise RuntimeError(PROMPT)
        raise TransientProviderError("AI_PROVIDER_UNAVAILABLE")

    worker = make_worker(store, handler)
    caplog.set_level(logging.DEBUG)

    async def scenario():
        for job in worker.queue.claim(2):
            await worker.execute(job)

    asyncio.run(scenario())
    text = "\n".join(record.getMessage() for record in caplog.records)
    assert str(crash) in text and "corr-crash" in text and "corr-retry" in text
    assert "PRIVATE PROMPT" not in text and "QR" not in text
    assert all(record.exc_info is None for record in caplog.records)


def test_every_non_success_terminal_calls_on_terminal_once_and_success_does_not(store, clock):
    calls = []

    def on_terminal(results, run_id, status, error_code, retryable):
        calls.append((run_id, status, error_code, retryable))

    expired, cancelled, permanent, ok = (
        store.add(deadline_in=5),
        store.add(),
        store.add(),
        store.add(),
    )

    async def handler(ctx):
        if ctx.job.run_id == cancelled:
            store.cancel(cancelled)
            await ctx.checkpoint()
        if ctx.job.run_id == permanent:
            raise PermanentProviderError("AI_OUTPUT_INVALID")
        await ctx.complete(lambda results: results.append("answer"))

    worker = Worker(
        store.queue("w", on_terminal), handler, clock=store.clock, rng=lambda: 0.0, heartbeat=3600
    )
    jobs = {job.run_id: job for job in worker.queue.claim(4)}
    clock.advance(6)  # only `expired` is past its deadline

    async def scenario():
        for job in jobs.values():
            await worker.execute(job)

    asyncio.run(scenario())
    assert sorted(calls, key=str) == sorted(
        [
            (expired, "EXPIRED", "AI_TIMEOUT", True),
            (cancelled, "CANCELLED", "AI_CANCELLED", False),
            (permanent, "FAILED", "AI_OUTPUT_INVALID", False),
        ],
        key=str,
    )
    assert store.rows[ok].run_status == "SUCCEEDED" and store.rows[ok].results == ["answer"]


def test_retries_exhausted_calls_on_terminal_with_the_final_error(store, clock):
    calls = []
    run_id = store.add(deadline_in=90)

    async def handler(ctx):
        raise TransientProviderError("AI_PROVIDER_UNAVAILABLE")

    worker = Worker(
        store.queue("w", lambda *args: calls.append(args[1:])),
        handler,
        clock=store.clock,
        rng=lambda: 0.0,
        heartbeat=3600,
    )

    async def scenario():
        while store.rows[run_id].run_status == "RUNNING" or store.rows[run_id].status == "QUEUED":
            jobs = worker.queue.claim(1)
            if not jobs:
                clock.advance(10)
                continue
            await worker.execute(jobs[0])

    asyncio.run(scenario())
    assert calls == [(run_id, "FAILED", "AI_PROVIDER_UNAVAILABLE", True)]


def test_release_and_capacity_deferral_do_not_consume_provider_retries(store, clock):
    run_id = store.add()
    failures = ["AI_CONCURRENCY_LIMIT", "AI_PROVIDER_UNAVAILABLE",
                "AI_PROVIDER_UNAVAILABLE", "AI_PROVIDER_UNAVAILABLE"]

    async def handler(ctx):
        raise TransientProviderError(failures.pop(0))

    worker = make_worker(store, handler)
    first = worker.queue.claim(1)[0]
    assert worker.queue.release(first)
    async def scenario():
        while failures:
            job = worker.queue.claim(1)[0]
            await worker.execute(job)
            if store.rows[run_id].status == "QUEUED":
                clock.advance((store.rows[run_id].next_attempt_at - clock()).total_seconds())
    asyncio.run(scenario())
    assert store.rows[run_id].provider_retries == 2
    assert store.rows[run_id].run_status == "FAILED"
