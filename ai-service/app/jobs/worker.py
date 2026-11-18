"""AI worker: `python -m app.jobs.worker`.

Claims jobs (bounded concurrency), keeps each lease alive with a heartbeat, checks cancellation and
deadline between steps and before persisting, retries transient provider failures with backoff
inside the run deadline, and on SIGTERM/SIGINT stops claiming, lets in-flight jobs finish for a
grace period, then releases the leases of the rest.

The job handler is injected (the run executor arrives in BE-16). It receives a JobContext and must
persist its result through `ctx.complete(write)`, which writes the result and the SUCCEEDED state in
one fenced transaction. Logs carry run/job IDs and correlationId only, never prompt or output
content.
"""

import asyncio
import logging
import signal
import sys
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from uuid import uuid4

from app.config import Settings
from app.jobs.queue import Job, OnTerminal, Write
from app.jobs.retry import may_retry, retry_delay
from app.jobs.sweeper import sweep
from app.persistence.db import create_pool
from app.providers.errors import ProviderError

log = logging.getLogger(__name__)

SHUTDOWN_GRACE_SECONDS = 30


class Interrupted(Exception):
    """The run was cancelled, passed its deadline, or this worker lost the lease."""

    def __init__(self, state: str):
        super().__init__(state)
        self.state = state


class JobContext:
    def __init__(self, worker: "Worker", job: Job):
        self.job, self._worker = job, worker
        self.completed = False

    async def checkpoint(self) -> None:
        """Call between steps: raises Interrupted when the run must stop."""
        await self._worker.checkpoint(self.job)

    async def complete(self, write: Write | None = None) -> str | None:
        """Persist `write(conn)` and SUCCEEDED atomically; cancel/deadline win if already set."""
        self.completed = True
        return await asyncio.to_thread(self._worker.queue.complete, self.job, write)


Handler = Callable[[JobContext], Awaitable[None]]


class Worker:
    def __init__(
        self,
        queue,
        handler: Handler | None,
        *,
        concurrency: int = 20,
        heartbeat: float = 10,
        retries: int = 2,
        grace: float = SHUTDOWN_GRACE_SECONDS,
        clock=None,
        rng=None,
        sweep_callback=None,
        poll_interval: float = 1.0,
    ):
        self.queue, self.handler = queue, handler
        self.concurrency, self.heartbeat, self.retries = concurrency, heartbeat, retries
        self.grace, self.poll_interval = grace, poll_interval
        self.clock = clock or (lambda: datetime.now(UTC))
        self.rng = rng
        self.sweep_callback = sweep_callback
        self.stopping = asyncio.Event()
        self.tasks: dict[asyncio.Task, Job] = {}

    def stop(self) -> None:
        self.stopping.set()

    async def checkpoint(self, job: Job) -> None:
        state = await asyncio.to_thread(self.queue.state, job)
        if state != "RUNNING":
            raise Interrupted(state)

    async def _beat(self, job: Job) -> None:
        while True:
            await asyncio.sleep(self.heartbeat)
            if not await asyncio.to_thread(self.queue.heartbeat, job):
                return

    async def execute(self, job: Job) -> None:
        pulse = asyncio.create_task(self._beat(job))
        ctx = JobContext(self, job)
        try:
            await self.checkpoint(
                job
            )  # deadline passed or cancelled before start -> no handler call
            await self.handler(ctx)
            if not ctx.completed:
                await ctx.complete()
        except Interrupted as exc:
            if exc.state in {"CANCELLED", "EXPIRED"}:
                await asyncio.to_thread(self.queue.finish, job, exc.state)
        except ProviderError as exc:
            await self._provider_failure(job, exc)
        except asyncio.CancelledError:
            raise
        except Exception:
            log.error(
                "job failed run_id=%s job_id=%s correlationId=%s",
                job.run_id,
                job.run_id,
                job.correlation_id,
            )
            await asyncio.to_thread(
                self.queue.finish, job, "FAILED", "AI_PROVIDER_UNAVAILABLE", False
            )
        finally:
            pulse.cancel()
            await asyncio.gather(pulse, return_exceptions=True)

    async def _provider_failure(self, job: Job, exc: ProviderError) -> None:
        state = await asyncio.to_thread(self.queue.state, job)
        if state in {"CANCELLED", "EXPIRED"}:
            await asyncio.to_thread(self.queue.finish, job, state)
            return
        if state != "RUNNING":
            return  # lease lost: the new owner decides
        deferred = exc.code == "AI_CONCURRENCY_LIMIT"
        if exc.retryable and (deferred or may_retry(job.provider_retries + 1, self.retries)):
            kwargs = {"rng": self.rng} if self.rng else {}
            delay = retry_delay(job.provider_retries + 1, exc.retry_after, **kwargs)
            if self.clock() + delay < job.deadline_at and await asyncio.to_thread(
                self.queue.reschedule, job, delay, provider_retry=not deferred
            ):
                log.info(
                    "job retry scheduled run_id=%s job_id=%s correlationId=%s attempt=%s",
                    job.run_id,
                    job.run_id,
                    job.correlation_id,
                    job.execution_attempt,
                )
                return
        log.info(
            "job failed run_id=%s job_id=%s correlationId=%s errorCode=%s",
            job.run_id,
            job.run_id,
            job.correlation_id,
            exc.code,
        )
        await asyncio.to_thread(self.queue.finish, job, "FAILED", exc.code, exc.retryable)

    async def run(self) -> None:
        loop = asyncio.get_running_loop()
        next_sweep = next_capacity = 0.0
        try:
            while not self.stopping.is_set():
                self.tasks = {task: job for task, job in self.tasks.items() if not task.done()}
                if loop.time() >= next_capacity:
                    await asyncio.to_thread(self.queue.capacity, self.concurrency, len(self.tasks))
                    next_capacity = loop.time() + self.heartbeat
                if self.sweep_callback and loop.time() >= next_sweep:
                    await asyncio.to_thread(self.sweep_callback)
                    next_sweep = loop.time() + 60
                if self.handler is not None and not self.stopping.is_set():
                    jobs = await asyncio.to_thread(
                        self.queue.claim, self.concurrency - len(self.tasks)
                    )
                    for job in jobs:
                        if self.stopping.is_set():  # signal arrived while the claim was in flight
                            await asyncio.to_thread(self.queue.release, job)
                        else:
                            self.tasks[asyncio.create_task(self.execute(job))] = job
                try:
                    await asyncio.wait_for(self.stopping.wait(), timeout=self.poll_interval)
                except TimeoutError:
                    pass
        finally:
            await self._drain()

    async def _drain(self) -> None:
        """Stop claiming; give in-flight jobs `grace` seconds, then release the rest."""
        live = {task: job for task, job in self.tasks.items() if not task.done()}
        if live:
            _, pending = await asyncio.wait(live, timeout=self.grace)
            for task in pending:
                job = live[task]
                await asyncio.to_thread(self.queue.release, job)
                log.info(
                    "job released on shutdown run_id=%s job_id=%s correlationId=%s",
                    job.run_id,
                    job.run_id,
                    job.correlation_id,
                )
                task.cancel()
            if pending:
                await asyncio.gather(*pending, return_exceptions=True)
        await asyncio.to_thread(self.queue.capacity, 0, 0)


async def serve(handler: Handler | None = None, on_terminal: OnTerminal | None = None) -> None:
    """Run the worker; the executor (BE-16) passes its handler and outbox writer `on_terminal`."""
    from app.jobs.queue import Queue

    settings = Settings.from_environment()
    pool = create_pool(settings)
    pool.open(wait=True)
    queue = Queue(pool, str(uuid4()), settings.ai_lease_seconds, on_terminal)
    worker = Worker(
        queue,
        handler,
        concurrency=settings.ai_worker_concurrency,
        heartbeat=settings.ai_heartbeat_seconds,
        retries=settings.ai_max_transient_retries,
        sweep_callback=lambda: sweep(pool, on_terminal),
    )
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: loop.call_soon_threadsafe(worker.stop))
    try:
        await worker.run()
    finally:
        pool.close()


def main() -> int:
    asyncio.run(serve())
    return 0


if __name__ == "__main__":
    sys.exit(main())
