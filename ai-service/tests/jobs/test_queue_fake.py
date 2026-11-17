"""Queue guarantees on the in-memory queue: exclusive claims, fencing, terminal immutability."""

import threading
from datetime import timedelta

import pytest
from app.jobs.queue import TERMINAL, check_transition
from app.jobs.retry import may_retry, retry_delay


def test_two_workers_claiming_concurrently_never_get_the_same_job(store):
    ids = {store.add() for _ in range(200)}
    claimed = {"a": [], "b": []}

    def drain(owner):
        queue = store.queue(owner)
        while jobs := queue.claim(3):
            claimed[owner].extend(job.run_id for job in jobs)

    threads = [threading.Thread(target=drain, args=(owner,)) for owner in claimed]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    everything = claimed["a"] + claimed["b"]
    assert len(everything) == len(set(everything)) == len(ids)
    assert set(everything) == ids


def test_expired_lease_is_reclaimed_with_higher_token_and_the_late_worker_changes_nothing(
    store, clock
):
    run_id = store.add()
    first, second = store.queue("worker-1"), store.queue("worker-2")
    [old] = first.claim(1)
    clock.advance(31)  # lease is 30 s
    [new] = second.claim(1)
    assert new.run_id == old.run_id and new.fencing_token > old.fencing_token

    written = []
    assert first.complete(old, written.append) is None
    assert first.heartbeat(old) is False
    assert first.finish(old, "FAILED", "AI_PROVIDER_UNAVAILABLE", True) is False
    assert first.release(old) is False
    assert written == [] and store.rows[run_id].run_status == "RUNNING"

    assert second.complete(new, lambda results: results.append("answer")) == "SUCCEEDED"
    assert store.rows[run_id].results == ["answer"]


def test_terminal_run_cannot_move_to_any_other_state(store):
    for terminal in TERMINAL:
        for target in ("QUEUED", "RUNNING", *TERMINAL):
            with pytest.raises(ValueError):
                check_transition(terminal, target)
    run_id = store.add()
    queue = store.queue("w")
    [job] = queue.claim(1)
    assert queue.finish(job, "FAILED", "AI_PROVIDER_UNAVAILABLE", True) is True
    assert queue.finish(job, "SUCCEEDED") is False
    assert queue.complete(job, lambda results: results.append("late")) is None
    assert queue.claim(1) == []
    assert store.rows[run_id].run_status == "FAILED" and store.rows[run_id].results == []


def test_cancelled_before_persist_ends_cancelled_without_writing(store):
    run_id = store.add()
    queue = store.queue("w")
    [job] = queue.claim(1)
    store.cancel(run_id)
    written = []
    assert queue.complete(job, written.append) == "CANCELLED"
    row = store.rows[run_id]
    assert written == [] and (row.error_code, row.retryable) == ("AI_CANCELLED", False)


def test_deadline_before_persist_ends_expired_without_writing(store, clock):
    run_id = store.add(deadline_in=20)
    queue = store.queue("w")
    [job] = queue.claim(1)
    clock.advance(21)  # still inside the 30 s lease
    written = []
    assert queue.complete(job, written.append) == "EXPIRED"
    row = store.rows[run_id]
    assert written == [] and (row.error_code, row.retryable) == ("AI_TIMEOUT", True)


def test_retry_policy_allows_two_retries_with_increasing_delays():
    assert [may_retry(attempt, 2) for attempt in (1, 2, 3)] == [True, True, False]
    for jitter in (0.0, 0.5, 0.999):
        delays = [retry_delay(attempt, rng=lambda j=jitter: j) for attempt in (1, 2, 3)]
        assert delays[0] < delays[1] < delays[2]
    assert retry_delay(1, retry_after=7, rng=lambda: 0) == timedelta(seconds=7)
