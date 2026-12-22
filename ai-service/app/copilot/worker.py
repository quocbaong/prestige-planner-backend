"""Durable Copilot execution with short, fenced database transactions."""

import asyncio
import logging
import time
from concurrent.futures import ThreadPoolExecutor
from contextvars import copy_context
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from functools import partial
from random import uniform
from uuid import UUID, uuid4

import httpx
from pydantic import ValidationError

from app.copilot import banner_vision
from app.copilot.banner import exhaust_neurons, generate_banner, record_neurons
from app.copilot.purge import run_purge
from app.copilot.repository import GenerationRepository
from app.copilot.schemas import GENERATION_REQUEST, BannerRequest
from app.copilot.service import split_job_input
from app.copilot.text_generation import TextOutputInvalidError, generate_text
from app.core.errors import AiError
from app.orchestration.executor import choose_provider, usage_for_settlement
from app.persistence.db import serializable, transaction
from app.providers.errors import OutputInvalidError, ProviderError, TransientProviderError
from app.providers.images.base import Image, ImageSafetyBlocked
from app.usage.budget import _lock, release
from app.usage.images import (
    IMAGES_PER_GENERATION,
    refund_banner,
    release_neurons,
    reserve_neurons,
)
from app.usage.pricing import BudgetUnavailable

log = logging.getLogger(__name__)
LEASE_SECONDS = 30
HEARTBEAT_SECONDS = 10


class LeaseLost(Exception):
    """The API cancelled the job, or its fence or retention window expired."""


def check_deadline(deadline):
    if datetime.now(UTC) >= deadline:
        raise TransientProviderError("AI_TIMEOUT")


class JobStore:
    def __init__(self, pool, cipher, daily_limit, neuron_cap):
        self.pool = pool
        self.cipher = cipher
        self.daily_limit = daily_limit
        self.neuron_cap = neuron_cap

    def claim(self, owner):
        with transaction(self.pool) as conn:
            return GenerationRepository(conn, self.cipher).claim(owner, lease_seconds=LEASE_SECONDS)

    def heartbeat(self, job):
        with transaction(self.pool) as conn:
            result = conn.execute(
                """
                UPDATE generation_artifacts
                SET lease_until = clock_timestamp() + (%s * interval '1 second')
                WHERE id = %s AND fencing_token = %s AND status = 'RUNNING'
                  AND lease_until > clock_timestamp() AND expires_at > clock_timestamp()
                """,
                (LEASE_SECONDS, job["id"], job["fencing_token"]),
            )
            return result.rowcount == 1

    def load(self, job):
        with transaction(self.pool) as conn:
            return GenerationRepository(conn, self.cipher).read_input(job["id"])

    def unchanged_images(self, job, parent_id, items):
        with transaction(self.pool) as conn:
            rows = conn.execute(
                "SELECT i.id, i.data, i.mime_type, i.width, i.height "
                "FROM generation_images i JOIN generation_artifacts g ON g.id=i.generation_id "
                "WHERE g.id=%s AND g.requester_ref=%s AND g.status='SUCCEEDED' "
                "AND g.expires_at>now() AND i.id=ANY(%s::uuid[])",
                (parent_id, job["requester_ref"],
                 [i["imageId"] for i in items if not i.get("suggestion")]),
            ).fetchall()
        retained = {str(row[0]): Image(*row[1:]) for row in rows}
        if len(retained) != sum(not i.get("suggestion") for i in items):
            raise ProviderError("AI_INPUT_INVALID", retryable=False)
        return retained

    def background(self, job, image_id):
        with transaction(self.pool) as conn:
            repo = GenerationRepository(conn, self.cipher)
            return repo.background(job["requester_ref"], image_id)

    def save_review(self, job, result):
        with transaction(self.pool) as conn:
            conn.execute(
                "UPDATE generation_artifacts SET encrypted_result=%s, updated_at=now(), "
                "version=version+1 WHERE id=%s AND fencing_token=%s AND status='SUCCEEDED' "
                "AND expires_at>now() AND encrypted_result IS NOT NULL",
                (self.cipher.encrypt(job["id"], result), job["id"], job["fencing_token"]),
            )

    def release_repair(self, reservation):
        serializable(self.pool, lambda conn: release(conn, reservation))

    @staticmethod
    def _lock_job(conn, job):
        row = conn.execute(
            """
            SELECT provider_call_started_at FROM generation_artifacts
            WHERE id = %s AND fencing_token = %s AND status = 'RUNNING'
              AND lease_until > clock_timestamp() AND expires_at > clock_timestamp()
            FOR UPDATE
            """,
            (job["id"], job["fencing_token"]),
        ).fetchone()
        if row is None:
            raise LeaseLost()
        return row[0] is not None

    def _reserve(self, conn, job, amount, *, expires, now, free_image=False):
        if self.daily_limit is None:
            raise BudgetUnavailable()
        start = now.replace(hour=0, minute=0, second=0, microsecond=0)
        end = start + timedelta(days=1)
        if not free_image:
            used = conn.execute(
                """
                SELECT COALESCE(SUM(amount), 0) FROM ai_budget_reservations
                WHERE period_start = %s AND period_end = %s
                  AND (state IN ('settled', 'unreported') OR (state = 'held' AND expires_at > %s))
                """,
                (start, end, now),
            ).fetchone()[0]
            if used + amount > self.daily_limit:
                raise BudgetUnavailable()
        reservation = uuid4()
        conn.execute(
            """
            INSERT INTO ai_budget_reservations (
                id, generation_id, requester_ref, feature, period_start, period_end,
                amount, state, expires_at
            ) VALUES (%s, %s, %s, 'COPILOT', %s, %s, %s, 'held', %s)
            """,
            (reservation, job["id"], job["requester_ref"], start, end, amount, expires),
        )
        return reservation

    def begin_scene(self, job, deadline, amount, *, review=False):
        """Reserve only dollars; the image call still owns its marker and neuron admission."""
        def begin(conn):
            _lock(conn)
            if review:
                row = conn.execute(
                    "SELECT id FROM generation_artifacts WHERE id=%s AND fencing_token=%s "
                    "AND status='SUCCEEDED' AND expires_at>now() FOR UPDATE",
                    (job["id"], job["fencing_token"]),
                ).fetchone()
                if not row:
                    raise LeaseLost()
            else:
                self._lock_job(conn, job)
            check_deadline(deadline)
            return self._reserve(
                conn, job, amount, now=datetime.now(UTC),
                expires=min(job["expires_at"], deadline + timedelta(seconds=LEASE_SECONDS)),
            )

        return serializable(self.pool, begin)

    def begin(self, job, deadline, amount, *, neurons, admission_hold, hold_repair, replace_repair):
        """Commit the fence check, budget/neurons and first-call marker together."""
        def begin(conn):
            _lock(conn)
            started = self._lock_job(conn, job)
            check_deadline(deadline)
            now = datetime.now(UTC)
            hold = None
            if neurons is None and admission_hold is not None and not started:
                # Provider configuration may change between admission and execution.
                release_neurons(conn, admission_hold)
            if neurons is not None:
                required = neurons * job.get("image_count", IMAGES_PER_GENERATION)
                if (admission_hold is not None and admission_hold.day == now.date()
                        and admission_hold.amount == required
                        and admission_hold.cap == self.neuron_cap):
                    # An earlier batch may have hit Cloudflare's upstream cap after admission.
                    usable = conn.execute(
                        """
                        SELECT 1 FROM ai_image_neuron_usage
                        WHERE day = %s AND used < %s AND reserved >= %s
                        FOR UPDATE
                        """,
                        (now.date(), self.neuron_cap, required),
                    ).fetchone()
                    if usable is None:
                        raise ProviderError("AI_QUOTA_EXCEEDED", retryable=True)
                    hold = admission_hold
                else:
                    if admission_hold is not None and not started:
                        release_neurons(conn, admission_hold)
                    decision = reserve_neurons(
                        conn, day=now.date(), amount=required, cap=self.neuron_cap,
                    )
                    if not decision.allowed:
                        raise ProviderError("AI_QUOTA_EXCEEDED", retryable=True)
                    hold = decision.reservation
            if replace_repair is not None:
                release(conn, replace_repair)
            # Allow time for settlement of an in-flight call after the execution deadline.
            expires = min(job["expires_at"], deadline + timedelta(seconds=LEASE_SECONDS))
            reservation = self._reserve(
                conn, job, amount, expires=expires, now=now, free_image=hold is not None,
            )
            repair = (self._reserve(conn, job, amount, expires=expires, now=now)
                      if hold_repair else None)
            check_deadline(deadline)
            repo = GenerationRepository(conn, self.cipher)
            if not started and not repo.mark_provider_call_started(job["id"], job["fencing_token"]):
                raise LeaseLost()
            return reservation, hold, repair

        return serializable(self.pool, begin)

    def settle(self, job, reservation, price, cost, tokens, *, exhausted=None):
        def settle(conn):
            _lock(conn)
            estimate, state = conn.execute(
                """
                SELECT amount, state FROM ai_budget_reservations
                WHERE id = %s AND generation_id = %s FOR UPDATE
                """,
                (reservation, job["id"]),
            ).fetchone()
            if state in {"settled", "unreported"}:
                return
            if exhausted is not None:
                exhaust_neurons(conn, exhausted)
            status = "unreported" if cost is None else "settled"
            # A late response can provide real usage after expiry/reclaim released the hold.
            conn.execute(
                """
                INSERT INTO ai_usage_events (
                    id, provider_request_ref, generation_id, execution_attempt, pricing_version,
                    input_tokens, output_tokens, reasoning_tokens, cached_input_tokens,
                    estimated_cost, settled_cost, state
                ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
                """,
                (uuid4(), str(reservation), job["id"], job["fencing_token"], price.version,
                 tokens.get("input_tokens", 0), tokens.get("output_tokens", 0),
                 tokens.get("reasoning_tokens", 0), tokens.get("cached_input_tokens", 0),
                 estimate, cost, status),
            )
            conn.execute(
                """
                UPDATE ai_budget_reservations SET amount = %s, state = %s,
                    version = version + 1, updated_at = now() WHERE id = %s
                """,
                (estimate if cost is None else cost, status, reservation),
            )

        serializable(self.pool, settle)

    def finish(self, job, deadline, *, result=None, provider=None, images=(), hold=None,
               error=None, retryable=False, admission_hold=None):
        def finish(conn):
            _lock(conn)
            started = self._lock_job(conn, job)
            repo = GenerationRepository(conn, self.cipher)
            if result is not None:
                check_deadline(deadline)
                for image_id, image in images:
                    if not repo.store_image(
                        job["id"], job["fencing_token"], image_id=image_id,
                        mime_type=image.mime_type, width=image.width, height=image.height,
                        data=image.data,
                    ):
                        raise LeaseLost()
                if images and result.get("artifact", {}).get("improvedFrom"):
                    parent_id = UUID(result["artifact"]["improvedFrom"])
                    previous = repo.read_result(parent_id)
                    if previous:
                        previous["suggestions"] = []
                        previous.pop("_adjustments", None)
                        previous.pop("_photoPlan", None)
                        previous["artifact"].pop("reviewSummary", None)
                        for item in previous["artifact"]["images"]:
                            item.pop("suggestion", None)
                        conn.execute(
                            "UPDATE generation_artifacts SET encrypted_result=%s, "
                            "version=version+1, updated_at=now() "
                            "WHERE id=%s AND requester_ref=%s AND status='SUCCEEDED'",
                            (self.cipher.encrypt(parent_id, previous), parent_id,
                             job["requester_ref"]),
                        )
                if hold is not None:
                    count = job.get("image_count", IMAGES_PER_GENERATION)
                    returned = sum(i.get("source") != "USER_BACKGROUND"
                                   for i in result["artifact"].get("images", []))
                    record_neurons(conn, hold, job.get("generated_count", returned), count)
                check_deadline(deadline)
            elif job["type"] == "BANNER":
                refund_banner(conn, job["id"])
                conn.execute(
                    "UPDATE generation_artifacts SET banner_quota_charged = false WHERE id = %s",
                    (job["id"],),
                )
                if not started and admission_hold is not None:
                    release_neurons(conn, admission_hold)

            # Also releases unused repair headroom, including on a reclaimed job.
            conn.execute(
                """
                UPDATE ai_budget_reservations SET state = 'released', version = version + 1,
                    updated_at = now() WHERE generation_id = %s AND state = 'held'
                """,
                (job["id"],),
            )
            try:
                repo.cas_update(
                    job["id"], job["version"], fencing_token=job["fencing_token"],
                    status="SUCCEEDED" if result is not None else "FAILED", result=result,
                    provider=provider, error_code=error, retryable=retryable,
                )
            except AiError as exc:
                if exc.code != "VERSION_CONFLICT":
                    raise
                raise LeaseLost() from None

        serializable(self.pool, finish)


class Execution:
    def __init__(self, store, job, settings, pricing, *, text_executor=None):
        self.store = store
        self.job = job
        self.settings = replace(
            settings, ai_provider_timeout_seconds=min(settings.ai_provider_timeout_seconds, 20),
        )
        self.pricing = pricing
        self.text_executor = text_executor
        self.deadline = min(
            job["expires_at"],
            job["created_at"] + timedelta(seconds=(
                settings.ai_banner_run_deadline_seconds if job.get("type") == "BANNER"
                else settings.ai_run_deadline_seconds
            )),
        )
        self.admission_hold = None
        self.available_hold = None
        self.repair_reservation = None
        self.text_calls = 0
        self.retries = 0

    def check_time(self):
        check_deadline(self.deadline)

    def retry_delay(self, error):
        self.check_time()
        if self.retries >= self.settings.ai_max_transient_retries:
            raise error
        self.retries += 1
        delay = max(uniform(0.5, 1) * 2 ** (self.retries - 1), error.retry_after or 0)
        if delay >= (self.deadline - datetime.now(UTC)).total_seconds():
            raise TransientProviderError("AI_TIMEOUT")
        return delay

    def begin(self, amount, *, neurons=None, hold_repair=False, replace_repair=None):
        reservation, hold, repair = self.store.begin(
            self.job, self.deadline, amount, neurons=neurons, admission_hold=self.available_hold,
            hold_repair=hold_repair, replace_repair=replace_repair,
        )
        # begin either consumes the admission hold or releases it for a different provider.
        self.available_hold = None
        if hold_repair or replace_repair is not None:
            self.repair_reservation = repair
        self.check_time()
        return reservation, hold

    def settle(self, reservation, price, cost, tokens, *, exhausted=None):
        self.store.settle(self.job, reservation, price, cost, tokens, exhausted=exhausted)

    def call_text(self, price, amount, invoke):
        self.text_calls += 1
        hold_repair = self.text_calls == 1 and self.settings.ai_max_schema_repairs > 0
        replace_repair = self.repair_reservation
        while True:
            reservation, _ = self.begin(
                amount, hold_repair=hold_repair, replace_repair=replace_repair,
            )
            hold_repair = False
            replace_repair = None
            try:
                result = invoke()
            except OutputInvalidError as exc:
                self.settle_text(reservation, price, exc.usage)
                raise
            except ProviderError as exc:
                self.settle_text(reservation, price, None)
                if not exc.retryable:
                    raise
                time.sleep(self.retry_delay(exc))
            else:
                self.settle_text(reservation, price, result.usage)
                return result

    def settle_text(self, reservation, price, usage):
        tokens = usage_for_settlement(usage)
        self.settle(reservation, price, price.cost(**tokens) if tokens else None, tokens or {})

    def call_scene_text(self, price, amount, invoke, *, deadline, review=False):
        """Reserve and settle each scene attempt separately without changing image or text quota."""
        if not review:
            self.check_time()
        check_deadline(deadline)
        reservation = (self.store.begin_scene(self.job, deadline, amount, review=True)
                       if review else self.store.begin_scene(self.job, deadline, amount))
        try:
            if not review:
                self.check_time()
            check_deadline(deadline)
        except Exception:
            self.store.release_repair(reservation)
            raise
        try:
            result = invoke()
        except OutputInvalidError as exc:
            self.settle_text(reservation, price, exc.usage)
            raise
        except Exception:
            self.settle_text(reservation, price, None)
            raise
        else:
            self.settle_text(reservation, price, result.usage)
            return result

    async def heartbeat(self):
        while True:
            await asyncio.sleep(HEARTBEAT_SECONDS)
            if not await asyncio.to_thread(self.store.heartbeat, self.job):
                return

    async def execute(self, registry, client):
        beat = asyncio.create_task(self.heartbeat())
        try:
            await self._execute(registry, client)
        except LeaseLost:
            # The API already owns cancellation and its refunds. A lost fence cannot write.
            if self.repair_reservation is not None:
                await asyncio.to_thread(self.store.release_repair, self.repair_reservation)
        finally:
            beat.cancel()
            await asyncio.gather(beat, return_exceptions=True)

    async def _execute(self, registry, client):
        finish = self.store.finish
        if self.job["provider_call_started_at"] is not None:
            await asyncio.to_thread(
                finish, self.job, self.deadline, error="AI_PROVIDER_UNAVAILABLE", retryable=True,
            )
            return
        try:
            try:
                payload = await asyncio.to_thread(self.store.load, self.job)
                if payload is None:
                    raise LeaseLost()
                payload, self.admission_hold = split_job_input(payload)
            except (KeyError, ValueError):
                raise ProviderError("AI_PROVIDER_UNAVAILABLE", retryable=True) from None
            self.available_hold = self.admission_hold
            self.check_time()
            self.banner_feedback = payload.pop("_feedback", [])
            self.banner_edit = payload.pop("_edit", None)
            request = GENERATION_REQUEST.validate_python(payload)
            images, hold = (), None
            if isinstance(request, BannerRequest):
                if self.banner_edit:
                    self.retained = await asyncio.to_thread(
                        self.store.unchanged_images, self.job, request.improveFrom,
                        self.banner_edit["images"],
                    )
                if request.backgroundId:
                    self.background = await asyncio.to_thread(
                        self.store.background, self.job, request.backgroundId,
                    )
                    if not self.background:
                        raise ProviderError("AI_INPUT_INVALID", retryable=False)
                result, images, hold = await generate_banner(
                    self, request, client, registry=registry,
                )
                if request.improveFrom:
                    result["artifact"]["improvedFrom"] = str(request.improveFrom)
                elif banner_vision.enabled(self.settings):
                    result["artifact"]["reviewStatus"] = "PENDING"
                provider = result["artifact"]["provider"]
            else:
                # BE-06 reserves and settles every call through this callback, including repairs.
                generate = partial(
                    generate_text, request, settings=self.settings, registry=registry,
                    pricing=self.pricing, deadline=self.deadline, call_with_budget=self.call_text,
                )
                artifact, missing, assumptions, warnings, suggestions, _ = await (
                    asyncio.get_running_loop().run_in_executor(
                        self.text_executor, copy_context().run, generate,
                    )
                )
                provider = choose_provider(self.settings)
                result = {
                    "artifact": artifact, "missingFields": missing,
                    "assumptions": assumptions, "warnings": warnings,
                    "suggestions": suggestions,
                }
            await asyncio.to_thread(
                finish, self.job, self.deadline, result=result, provider=provider,
                images=images, hold=hold,
            )
            if images and result["artifact"].get("reviewStatus") == "PENDING":
                try:
                    await asyncio.to_thread(banner_vision.review_set, self, request, images, result)
                except Exception:
                    log.warning("Unable to persist optional banner review")
            return
        except BudgetUnavailable:
            error, retryable = "AI_BUDGET_UNAVAILABLE", True
        except (TextOutputInvalidError, ImageSafetyBlocked, ValidationError):
            error, retryable = "AI_OUTPUT_INVALID", True
        except ProviderError as exc:
            error = exc.code if exc.code != "AI_INPUT_INVALID" else "AI_OUTPUT_INVALID"
            retryable = exc.retryable or error == "AI_BUDGET_UNAVAILABLE"
        await asyncio.to_thread(
            finish, self.job, self.deadline, error=error, retryable=retryable,
            admission_hold=self.admission_hold,
        )


async def serve_copilot(pool, settings, registry, pricing, cipher):
    store = JobStore(pool, cipher, settings.ai_daily_cost_limit, settings.ai_image_neuron_daily_cap)
    owner = f"copilot-{uuid4()}"
    capacity = settings.ai_worker_concurrency
    # Blocking text inference and its retries must leave the default executor free for leases.
    text_executor = ThreadPoolExecutor(max_workers=capacity, thread_name_prefix="copilot-text")
    active = set()

    async def run_job(job, client):
        try:
            await Execution(
                store, job, settings, pricing, text_executor=text_executor,
            ).execute(registry, client)
        except Exception:
            # DB/provider exceptions can carry sensitive parameters.
            log.error("Copilot generation execution failed")

    try:
        async with httpx.AsyncClient() as client, asyncio.TaskGroup() as tasks:
            tasks.create_task(run_purge(pool, cipher))
            while True:
                if len(active) >= capacity:
                    await asyncio.wait(active, return_when=asyncio.FIRST_COMPLETED)
                    continue
                try:
                    job = await asyncio.to_thread(store.claim, owner)
                except Exception:
                    log.error("Copilot generation claim failed")
                    job = None
                if job is None:
                    await asyncio.sleep(1)
                    continue
                task = tasks.create_task(run_job(job, client))
                active.add(task)
                task.add_done_callback(active.discard)
    finally:
        # In-flight synchronous calls can still settle usage before the pool closes.
        await asyncio.to_thread(text_executor.shutdown, cancel_futures=True)
