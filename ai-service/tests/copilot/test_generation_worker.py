import asyncio
import json
from concurrent.futures import ThreadPoolExecutor
from contextlib import nullcontext
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from threading import Event
from types import SimpleNamespace
from uuid import uuid4

import httpx
import pytest
from app.api import public_generations
from app.config import Secret, Settings
from app.copilot import purge, service, text_generation, worker
from app.copilot.banner import selection
from app.core.errors import register_error_handlers
from app.providers.base import GenerationResult, Usage
from app.providers.images.base import (
    Image,
    ImageQuotaExhausted,
    ImageResult,
    ImageUsage,
)
from app.usage.images import NeuronReservation
from app.usage.pricing import BudgetUnavailable, Price
from fastapi import FastAPI
from fastapi.testclient import TestClient

CAP = Decimal(9900)
NEURONS = Decimal("156.3")
IMAGE = Image(b"draft", "image/jpeg", 1280, 720)
BRIEF = {
    "type": "BANNER", "brief": "An evening festival", "locale": "en-US",
    "timezone": "UTC",
}
OPENAI_PRICE = Price("test", Decimal("0.25"), None, Decimal("1.50"), None, None,
                     image=Decimal("0.0336"))
CF_PRICE = Price("test", None, None, None, None, None, image=Decimal(0),
                 neurons_per_image=NEURONS)
TEXT_PRICE = Price("test", Decimal(1), Decimal(1), Decimal(1), Decimal(1), None)


class FakeRepository:
    def __init__(self, *, admitted=True, generation_type="BANNER"):
        now = datetime.now(UTC)
        self.row = {
            "id": uuid4(), "type": generation_type, "status": "RUNNING",
            "version": 2, "requester_ref": "organizer", "fencing_token": 1,
            "provider_call_started_at": None, "created_at": now,
            "expires_at": now + timedelta(days=1),
        }
        self.hold = NeuronReservation(now.date(), NEURONS * 4, CAP)
        self.neurons = self.hold.amount if admitted else Decimal(0)
        self.quota = "CHARGED"
        self.daily_limit = Decimal(5)
        self.images = []
        self.result = None
        self.usage = []
        self.reservations = {}
        self.payload = {**BRIEF, "type": generation_type}
        if admitted:
            self.payload["_neuronReservation"] = {
                "day": str(now.date()), "amount": str(self.hold.amount), "cap": str(CAP),
            }
        self.connection = self

    def _active(self, job):
        if self.row["status"] != "RUNNING" or job["fencing_token"] != self.row["fencing_token"]:
            raise worker.LeaseLost()

    def load(self, job):
        self._active(job)
        return self.payload

    def begin(self, job, deadline, amount, *, neurons, admission_hold, hold_repair, replace_repair):
        self._active(job)
        worker.check_deadline(deadline)
        if amount > self.daily_limit:
            raise BudgetUnavailable()
        hold = admission_hold if neurons is not None else None
        if neurons is not None and hold is None:
            hold = self.hold
            self.neurons += hold.amount
        if replace_repair is not None:
            self.release_repair(replace_repair)
        self.row["provider_call_started_at"] = datetime.now(UTC)
        reservation = uuid4()
        self.reservations[reservation] = amount
        repair = uuid4() if hold_repair else None
        if repair is not None:
            self.reservations[repair] = amount
        return reservation, hold, repair

    def settle(self, job, reservation, price, cost, tokens, *, exhausted):
        self.reservations.pop(reservation)
        self.usage.append((price, cost, tokens))
        if exhausted is not None:
            self.neurons = CAP

    def release_repair(self, reservation):
        self.reservations.pop(reservation, None)

    def lock(self, generation_id):
        assert generation_id == self.row["id"]
        return self.row

    def retained_input(self, generation_id):
        return self.payload

    def cas_update(self, generation_id, version, *, status, error_code, retryable):
        self.row.update(status=status, error_code=error_code, retryable=retryable)
        count = len(self.images)
        self.images.clear()
        self.payload = None
        return {**self.row, "purged_image_count": count}


@pytest.fixture
def execution(monkeypatch):
    """Use the real finish transaction and the API's existing cancel decision."""
    def make(repo, *, openai=False, max_retries=0, limit=Decimal(5)):
        repo.daily_limit = limit
        settings = Settings(
            ai_daily_cost_limit=limit, ai_image_openai_enabled=openai, openai_api_key=Secret("test-openai-key"),
            ai_max_transient_retries=max_retries,
        )
        price = SimpleNamespace(resolve=lambda name, *_a, **_k: {
            "openai": OPENAI_PRICE, "cloudflare": CF_PRICE, "deepseek": TEXT_PRICE,
        }[name])

        class FinishConnection:
            def execute(self, sql, params):
                if "SELECT provider_call_started_at" in sql:
                    assert "FOR UPDATE" in sql
                    repo._active({"fencing_token": params[1]})
                    return SimpleNamespace(fetchone=lambda: (repo.row["provider_call_started_at"],))
                if "UPDATE ai_budget_reservations" in sql:
                    repo.reservations.clear()
                elif "UPDATE ai_image_neuron_usage" in sql:
                    assert params[1] == params[2]  # Move the spend without reducing the total.
                    return SimpleNamespace(rowcount=1)
                else:
                    assert "banner_quota_charged = false" in sql

        class FinishRepository:
            def __init__(self, *_args):
                pass

            def store_image(self, generation_id, fence, **image):
                repo.images.append(image)
                return True

            def cas_update(self, generation_id, version, **values):
                repo.result = values["result"]
                repo.row.update(values)

        def refund(conn, generation_id):
            assert generation_id == repo.row["id"]
            repo.quota = "REFUNDED"

        def release_neurons(conn, hold):
            repo.neurons -= hold.amount

        monkeypatch.setattr(worker, "serializable", lambda pool, work: work(FinishConnection()))
        monkeypatch.setattr(worker, "_lock", lambda conn: None)
        monkeypatch.setattr(worker, "refund_banner", refund)
        monkeypatch.setattr(worker, "release_neurons", release_neurons)
        monkeypatch.setattr(worker, "GenerationRepository", FinishRepository)
        monkeypatch.setattr(service, "refund_banner", refund)
        monkeypatch.setattr(service, "release_neurons", release_neurons)
        repo.finish = worker.JobStore(None, None, limit, CAP).finish
        domain = service.GenerationService(settings)
        monkeypatch.setattr(domain, "_command", lambda actor, operation, key, body, fn: fn(repo))
        return worker.Execution(repo, repo.row.copy(), settings, price), domain

    return make


def install_providers(monkeypatch, repo, *, openai=None, cloudflare=None, on_call=None):
    calls = []

    def fake(name, response):
        class Provider:
            def __init__(self, *_args, **_kwargs):
                pass

            async def generate_images(self, prompt, count, aspect, deadline, model):
                assert repo.row["provider_call_started_at"] is not None
                assert count == 4 and aspect == "16:9"
                assert len(prompt) == 4 and len(set(prompt)) == 4
                assert all("pseudo-text" in image_prompt for image_prompt in prompt)
                calls.append(name)
                if on_call is not None:
                    on_call()
                if isinstance(response, Exception):
                    raise response
                assert response is not None, "unexpected provider call"
                return ImageResult(
                    [IMAGE] * response, 4 - response, name,
                    tuple(ImageUsage(images=int(i < response), input_tokens=100,
                                     output_text_tokens=0) for i in range(4)),
                )

        return Provider

    monkeypatch.setattr(selection, "OpenAIImageProvider", fake("openai", openai))
    monkeypatch.setattr(selection, "CloudflareImageProvider", fake("cloudflare", cloudflare))
    return calls


def test_reclaim_does_not_repeat_provider_or_reduce_neurons(monkeypatch, execution):
    repo = FakeRepository()
    run, _ = execution(repo)
    calls = install_providers(monkeypatch, repo, cloudflare=4)

    finish = repo.finish

    def crash_before_persist(*args, **kwargs):
        raise RuntimeError("worker stopped")

    repo.finish = crash_before_persist
    with pytest.raises(RuntimeError, match="worker stopped"):
        asyncio.run(run.execute(None, None))
    repo.finish = finish
    assert repo.row["provider_call_started_at"] is not None
    repo.reservations[uuid4()] = Decimal("0.1")
    repo.row["fencing_token"] += 1
    before = repo.neurons
    reclaimed = worker.Execution(repo, repo.row.copy(), run.settings, run.pricing)
    asyncio.run(reclaimed.execute(None, None))
    assert calls == ["cloudflare"]
    assert (repo.row["status"], repo.row["error_code"], repo.row["retryable"]) == (
        "FAILED", "AI_PROVIDER_UNAVAILABLE", True,
    )
    assert repo.neurons == before == NEURONS * 4
    assert repo.quota == "REFUNDED" and not repo.reservations


@pytest.mark.parametrize("count", [0, 3])
def test_safety_filter_quota_and_warning(monkeypatch, execution, count):
    repo = FakeRepository()
    run, _ = execution(repo)
    calls = install_providers(monkeypatch, repo, cloudflare=count)
    asyncio.run(run.execute(None, None))
    assert calls == ["cloudflare"]
    assert repo.neurons == NEURONS * 4
    if count == 0:
        assert repo.row["status"] == "FAILED" and repo.row["retryable"]
        assert repo.row["error_code"] == "AI_OUTPUT_INVALID"
        assert repo.quota == "REFUNDED" and not repo.images
    else:
        assert repo.row["status"] == "SUCCEEDED" and repo.quota == "CHARGED"
        assert repo.result["artifact"]["aiGenerated"] is True
        assert repo.result["warnings"] == [{"code": "SAFETY_FILTERED"}]
        assert len(repo.images) == count


def test_cloudflare_exhaustion_discards_images_at_cap(monkeypatch, execution):
    repo = FakeRepository()
    run, _ = execution(repo)
    exhausted = ImageQuotaExhausted()
    exhausted.usage_units += (ImageUsage(images=1, neurons=NEURONS),)
    calls = install_providers(monkeypatch, repo, cloudflare=exhausted)
    asyncio.run(run.execute(None, None))
    assert calls == ["cloudflare"]
    assert repo.row["error_code"] == "AI_QUOTA_EXCEEDED" and repo.row["retryable"]
    assert repo.neurons == CAP and repo.quota == "REFUNDED" and not repo.images


def test_openai_503_falls_back_for_entire_batch(execution):
    repo = FakeRepository(admitted=False)
    run, _ = execution(repo, openai=True, max_retries=2)
    calls = []

    async def send(request):
        if request.url.host == "api.openai.com":
            calls.append("openai")
            return httpx.Response(503)
        calls.append("cloudflare")
        # Minimal JPEG markers with a 1280x720 start-of-frame segment.
        encoded = "/9j/wAALCALQBQABAREA"
        return httpx.Response(200, json={"success": True, "result": {"image": encoded}})

    async def run_generation():
        async with httpx.AsyncClient(transport=httpx.MockTransport(send)) as client:
            await run.execute(None, client)

    asyncio.run(run_generation())
    assert calls == ["openai"] * 4 + ["cloudflare"] * 4
    assert repo.row["status"] == "SUCCEEDED"
    assert repo.result["artifact"]["provider"] == "cloudflare" and len(repo.images) == 4
    assert [(price, cost) for price, cost, _ in repo.usage] == [
        (OPENAI_PRICE, None), (CF_PRICE, Decimal(0)),
    ]


@pytest.mark.parametrize("limit", [Decimal("0.01"), None])
def test_openai_budget_fallback_requires_configured_daily_limit(monkeypatch, execution, limit):
    repo = FakeRepository(admitted=False)
    run, _ = execution(repo, openai=True, limit=limit)
    calls = install_providers(monkeypatch, repo, cloudflare=4)
    asyncio.run(run.execute(None, None))
    if limit is None:
        assert calls == [] and repo.row["error_code"] == "AI_BUDGET_UNAVAILABLE"
        assert repo.quota == "REFUNDED" and repo.neurons == 0
    else:
        assert calls == ["cloudflare"] and repo.row["status"] == "SUCCEEDED"
        assert repo.result["artifact"]["provider"] == "cloudflare"


@pytest.mark.parametrize("already_saved", [False, True])
def test_cancel_during_openai_call_discards_results_but_settles_usage(
    monkeypatch, execution, already_saved,
):
    repo = FakeRepository(admitted=False)
    run, domain = execution(repo, openai=True)

    def cancel():
        if already_saved:
            repo.images.append({"id": uuid4()})
        domain.cancel("organizer", "cancel-key", repo.row["id"], repo.row["version"])

    calls = install_providers(monkeypatch, repo, openai=4, on_call=cancel)
    asyncio.run(run.execute(None, None))
    assert calls == ["openai"] and repo.row["status"] == "CANCELLED"
    assert repo.result is None and not repo.images and repo.payload is None
    assert repo.quota == ("CHARGED" if already_saved else "REFUNDED")
    assert repo.usage[0][1] == OPENAI_PRICE.image_cost(4) + OPENAI_PRICE.cost(input_tokens=400)


def test_cancel_during_cloudflare_call_keeps_neurons_counted(monkeypatch, execution):
    repo = FakeRepository()
    run, domain = execution(repo)

    def cancel():
        domain.cancel("organizer", "cancel-key", repo.row["id"], repo.row["version"])

    calls = install_providers(monkeypatch, repo, cloudflare=4, on_call=cancel)
    asyncio.run(run.execute(None, None))
    assert calls == ["cloudflare"] and repo.row["status"] == "CANCELLED"
    assert repo.quota == "REFUNDED" and repo.neurons == NEURONS * 4
    assert not repo.images and repo.usage[0][1] == 0


def test_overdue_before_call_refunds_admission_hold(monkeypatch, execution):
    repo = FakeRepository()
    repo.row["created_at"] -= timedelta(minutes=10)
    run, _ = execution(repo)
    calls = install_providers(monkeypatch, repo, cloudflare=4)
    asyncio.run(run.execute(None, None))
    assert not calls and repo.row["provider_call_started_at"] is None
    assert repo.neurons == 0 and repo.quota == "REFUNDED"
    assert repo.row["error_code"] == "AI_TIMEOUT"


def test_text_reserves_repair_and_settles_both_calls(monkeypatch, execution):
    repo = FakeRepository(admitted=False, generation_type="DESCRIPTION")
    run, _ = execution(repo)
    monkeypatch.setattr(text_generation, "choose_provider", lambda settings: "deepseek")
    monkeypatch.setattr(worker, "choose_provider", lambda settings: "deepseek")
    calls = []

    def generate(*args):
        assert repo.row["provider_call_started_at"] is not None
        calls.append(len(repo.reservations))
        body = ('{}' if len(calls) == 1 else
                '{"artifact":{"description":"Join us for an evening festival.",'
                '"shortDesc":"Festival"},'
                '"missingFields":[],"assumptions":[],"warnings":[]}')
        return GenerationResult(body, [], "stop", Usage(20, 10, 0))

    monkeypatch.setattr(
        text_generation, "get_inference_provider",
        lambda settings: SimpleNamespace(generate=generate),
    )
    registry = SimpleNamespace(pin_for_run=lambda name: (uuid4(), "Write a description."))
    asyncio.run(run.execute(registry, None))
    assert calls == [2, 1] and not repo.reservations
    assert repo.row["status"] == "SUCCEEDED" and len(repo.usage) == 2
    assert repo.result["artifact"] == {
        "description": "Join us for an evening festival.", "shortDesc": "Festival",
    }


def test_worker_finishes_second_generation_while_first_provider_is_blocked(monkeypatch):
    async def scenario():
        loop = asyncio.get_running_loop()
        # Make use of a separate text executor observable even with just one default thread.
        loop.set_default_executor(ThreadPoolExecutor(max_workers=1))
        rows = [
            FakeRepository(admitted=False, generation_type="DESCRIPTION").row
            for _ in range(2)
        ]
        first, second = rows
        second["requester_ref"] = "another-organizer"
        jobs = iter(rows)
        claimed = []
        finished = []
        first_started = asyncio.Event()
        second_finished = asyncio.Event()
        release_first = Event()

        def claim(owner):
            job = next(jobs, None)
            if job is not None:
                claimed.append(job["id"])
            return job

        def load(job):
            return {**BRIEF, "type": "DESCRIPTION", "brief": job["requester_ref"]}

        def generate(messages, *_args):
            brief = json.loads(messages[1]["content"])["untrusted_data"]["brief"]
            if brief == first["requester_ref"]:
                loop.call_soon_threadsafe(first_started.set)
                assert release_first.wait(timeout=10)
            body = ('{"artifact":{"description":"An evening festival.","shortDesc":"Festival"},'
                    '"missingFields":[],"assumptions":[],"warnings":[]}')
            return GenerationResult(body, [], "stop", Usage(20, 10, 0))

        def finish(job, deadline, *, result, **kwargs):
            assert result["artifact"]["description"] == "An evening festival."
            finished.append(job["id"])
            if job == second:
                loop.call_soon_threadsafe(second_finished.set)

        async def idle_purge(pool, cipher):
            await asyncio.Future()

        store = SimpleNamespace(
            claim=claim, load=load, finish=finish,
            begin=lambda *args, **kwargs: (uuid4(), None, None),
            settle=lambda *args, **kwargs: None,
        )
        monkeypatch.setattr(worker, "JobStore", lambda *args: store)
        monkeypatch.setattr(worker, "choose_provider", lambda settings: "deepseek")
        monkeypatch.setattr(worker, "run_purge", idle_purge)
        monkeypatch.setattr(text_generation, "choose_provider", lambda settings: "deepseek")
        monkeypatch.setattr(
            text_generation, "get_inference_provider",
            lambda settings: SimpleNamespace(generate=generate),
        )
        settings = Settings(ai_worker_concurrency=2, ai_daily_cost_limit=Decimal(5))
        registry = SimpleNamespace(pin_for_run=lambda name: (uuid4(), "Write a description."))
        pricing = SimpleNamespace(resolve=lambda *args, **kwargs: TEXT_PRICE)
        task = asyncio.create_task(
            worker.serve_copilot(None, settings, registry, pricing, None),
        )
        try:
            await asyncio.wait_for(first_started.wait(), timeout=5)
            await asyncio.wait_for(second_finished.wait(), timeout=5)
            assert claimed == [first["id"], second["id"]]
            assert finished == [second["id"]]
        finally:
            release_first.set()
            task.cancel()
            with pytest.raises(asyncio.CancelledError):
                await task

    asyncio.run(scenario())


def test_purge_releases_expired_holds_and_get_returns_410(monkeypatch):
    repo = FakeRepository()
    repo.row.update(
        status="RUNNING", event_id=None, expires_at=datetime.now(UTC) - timedelta(seconds=1),
    )
    repo.images.append({"id": uuid4()})
    repo.result = b"ciphertext"
    repo.reservations[uuid4()] = Decimal(1)

    class PurgeConnection:
        def execute(self, sql, params=()):
            if "UPDATE generation_artifacts" in sql:
                assert "FOR UPDATE SKIP LOCKED" in sql
                assert "encrypted_input = ''::bytea, encrypted_result = NULL" in sql
                assert "expires_at <= now()" in sql
                repo.row["status"] = "EXPIRED"
                payload = repo.payload
                repo.payload = repo.result = None
                return SimpleNamespace(fetchall=lambda: [
                    (repo.row["id"], "BANNER", "RUNNING", None, payload),
                ])
            if "DELETE FROM generation_images" in sql:
                repo.images.clear()
                return SimpleNamespace(rowcount=1)
            assert "generation_id IS NOT NULL AND state = 'held' AND expires_at <= now()" in sql
            repo.reservations.clear()

        def transaction(self):
            return nullcontext()

    conn = PurgeConnection()
    monkeypatch.setattr(purge, "serializable", lambda pool, work: work(conn))
    monkeypatch.setattr(purge, "_lock", lambda conn: None)
    def release_neurons(connection, hold):
        repo.neurons -= hold.amount

    monkeypatch.setattr("app.usage.images.release_neurons", release_neurons)
    cipher = SimpleNamespace(decrypt=lambda generation_id, value: value)
    purge.purge(None, cipher)
    assert repo.row["status"] == "EXPIRED" and repo.payload is repo.result is None
    assert not repo.images and not repo.reservations
    assert repo.neurons == 0  # The admission hold must be released before its payload is erased.

    domain = service.GenerationService(Settings())
    stored = SimpleNamespace(get=lambda generation_id: repo.row)
    monkeypatch.setattr(domain, "_run", lambda work: work(stored))
    app = FastAPI()
    app.include_router(public_generations.router)
    register_error_handlers(app)
    app.dependency_overrides[public_generations.service] = lambda: domain
    app.dependency_overrides[public_generations.organizer] = lambda: SimpleNamespace(
        userId="organizer",
    )
    app.dependency_overrides[public_generations.event_client] = lambda: None
    with TestClient(app) as client:
        response = client.get(f"{public_generations.GENERATION_PATH}/{repo.row['id']}")
    assert response.status_code == 410
    assert response.json()["code"] == "AI_ARTIFACT_EXPIRED"
