import json
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from types import SimpleNamespace
from uuid import uuid4

import pytest
from app.api import public_generations
from app.config import Secret, Settings
from app.copilot import service
from app.core.errors import AiError
from app.main import create_app
from app.security.user_auth import Principal, require_user
from app.usage.images import NeuronDecision, NeuronReservation
from app.usage.quota import Decision
from fastapi.testclient import TestClient

PATH = public_generations.GENERATION_PATH
DRAFT = {"type": "DESCRIPTION", "brief": "Write an event description",
         "locale": "en-US", "timezone": "Asia/Ho_Chi_Minh", "formRevision": 5}
BANNER = {**DRAFT, "type": "BANNER"}
EVENT = str(uuid4())


class Events:
    def __init__(self):
        self.allowed = True
        self.checks = []

    async def copilot_owner(self, event_id, actor):
        self.checks.append((str(event_id), actor))
        return self.allowed


class Repository:
    def __init__(self):
        self.rows = {}
        self.inputs = {}
        self.results = {}
        self.images = {}
        self.keys = {}
        self.banner_slots = set()
        self.text_slots = set()
        self.slot_owner = {}
        self.limit = 5
        self.can_reserve = True
        self.reservations = []
        self.now = datetime.now(UTC)
        self.connection = self

    def create(self, generation_id, *, requester_ref, generation_type, input_payload, event_id,
               form_revision, retry_of):
        self.inputs[generation_id] = input_payload
        self.rows[generation_id] = {
            "id": generation_id, "requester_ref": requester_ref, "event_id": event_id,
            "type": generation_type, "status": "QUEUED", "version": 1, "retry_of": retry_of,
            "created_at": self.now, "expires_at": self.now + timedelta(days=1),
            "form_revision": form_revision, "source_revision": None, "retryable": False,
            "error_code": None, "provider_call_started_at": None,
        }
        return self.rows[generation_id].copy()

    def get(self, generation_id):
        return self.rows.get(generation_id)

    lock = get

    def retained_input(self, generation_id):
        return self.inputs.get(generation_id)

    def read_result(self, generation_id):
        return self.results.get(generation_id)

    def image(self, generation_id, image_id):
        if self.rows[generation_id]["status"] == "SUCCEEDED":
            return self.images.get((generation_id, image_id))
        return None

    def cas_update(self, generation_id, version, *, status, error_code, retryable):
        self.inputs.pop(generation_id)
        row = self.rows[generation_id]
        assert row["version"] == version
        row.update(status=status, version=version + 1, error_code=error_code, retryable=retryable)
        ids = [key for key in self.images if key[0] == generation_id]
        for key in ids:
            self.images.pop(key)
        return {**row, "purged_image_count": len(ids)}

    def execute(self, sql, params=()):
        if sql == "SELECT now()":
            return SimpleNamespace(fetchone=lambda: (self.now,))
        slots = self.text_slots if "ai_copilot_text_quota" in sql else self.banner_slots
        assert "ai_copilot_text_quota" in sql or "ai_banner_quota" in sql
        used = sum(self.slot_owner.get(slot) == params[0] for slot in slots)
        return SimpleNamespace(fetchone=lambda: (used,))

    def charge_banner(self, conn, generation_id, actor, limit, *, now):
        assert len(self.banner_slots) < limit
        self.banner_slots.add(generation_id)
        self.slot_owner[generation_id] = actor
        return Decision(True)

    def mark_banner_charged(self, generation_id):
        assert generation_id in self.banner_slots

    def reserve_neurons(self, conn, *, day, amount, cap):
        if not self.can_reserve:
            quota = service.quota_denial("CLOUDFLARE_NEURON_LIMIT",
                                         service.next_quota_day(self.now), self.now)
            return NeuronDecision(False, quota.code, quota.reason,
                                  quota.retry_after, quota.reset_at)
        self.reservations.append(NeuronReservation(day, amount, Decimal(cap)))
        return NeuronDecision(True, reservation=self.reservations[-1])

    def charge_text(self, conn, generation_id, actor, settings, *, now):
        self.text_slots.add(generation_id)
        self.slot_owner[generation_id] = actor
        return Decision(True)

    def lock_and_find(self, conn, actor, operation, key, digest):
        replay = self.keys.get((actor, operation, key))
        if replay and replay[0] != digest:
            raise AiError("IDEMPOTENCY_CONFLICT", 409, "Idempotency key conflict")
        return replay

    def record(self, conn, actor, operation, key, digest, ref):
        self.keys[(actor, operation, key)] = (digest, ref)


@pytest.fixture
def api(monkeypatch):
    repo = Repository()
    events = Events()
    settings = Settings(ai_enabled=True, ai_copilot_enabled=True)
    domain = service.GenerationService(settings)
    app = create_app(settings)
    identity = SimpleNamespace(principal=Principal("alice", "ORGANIZER"))
    app.dependency_overrides[require_user] = lambda: identity.principal
    app.dependency_overrides[public_generations.event_client] = lambda: events
    app.dependency_overrides[public_generations.service] = lambda: domain
    monkeypatch.setattr(domain, "_run", lambda fn, **_: fn(repo))
    monkeypatch.setattr(service, "_lock", lambda conn: None)
    monkeypatch.setattr(service, "get_banner_daily_limit", lambda conn: repo.limit)
    monkeypatch.setattr(service, "refund_banner", lambda conn, gid: repo.banner_slots.remove(gid))
    monkeypatch.setattr(
        service, "release_neurons", lambda conn, hold: repo.reservations.remove(hold),
    )
    for name in ("charge_banner", "charge_text", "reserve_neurons", "lock_and_find", "record"):
        monkeypatch.setattr(service, name, getattr(repo, name))

    class Client(TestClient):
        def command(self, key, body, suffix=""):
            return self.post(PATH + suffix, json=body, headers={"Idempotency-Key": key})

    return Client(app), repo, events, identity


def test_create_replays_normalized_body_and_rechecks_ownership(api):
    client, repo, events, _ = api
    body = {**DRAFT, "eventId": EVENT}
    first = client.command("create", body)
    assert first.status_code == 202, first.text
    value = first.json()
    assert value["status"] == "QUEUED" and value["artifact"] is None
    assert value["formRevision"] == 5
    assert first.headers["Location"] == f"{PATH}/{value['id']}"
    replay = client.command("create", {**body, "constraints": {}})
    assert replay.status_code == 200 and replay.json()["id"] == value["id"]
    assert len(repo.text_slots) == len(repo.rows) == 1
    conflict = client.command("create", {**body, "brief": "Different brief"})
    assert conflict.status_code == 409 and conflict.json()["code"] == "IDEMPOTENCY_CONFLICT"
    events.allowed = False
    assert client.command("create", body).status_code == 404
    assert client.get(first.headers["Location"]).status_code == 404
    assert all(check == (EVENT, "alice") for check in events.checks)


@pytest.mark.parametrize("body", [
    {**BANNER, "brief": "", "constraints": {"existingContent": "An existing title"}},
    {**DRAFT, "timezone": "Not/IANA"},
    {**DRAFT, "locale": "fr-FR"},
    {**DRAFT, "constraints": {"maxItems": 1}},
    {**DRAFT, "requester": "mallory"},
    {**DRAFT, "brief": "x" * 8001},
    {**DRAFT, "brief": "\ud800"},
])
def test_rejects_invalid_input_before_admission(api, body):
    client, repo, events, _ = api
    response = client.post(PATH, content=json.dumps(body), headers={
        "Content-Type": "application/json", "Idempotency-Key": "invalid",
    })
    assert response.status_code == 422, response.text
    assert response.json()["code"] == "AI_INPUT_INVALID"
    assert not repo.rows and not events.checks


def test_role_feature_key_and_payload_size(api):
    client, repo, _, identity = api
    identity.principal = Principal("alice", "ATTENDEE")
    denied = client.command("create", DRAFT)
    assert denied.status_code == 403 and denied.json()["code"] == "AI_FEATURE_FORBIDDEN"
    identity.principal = Principal("alice", "ORGANIZER")
    assert client.post(PATH, json=DRAFT).status_code == 422
    assert client.command("bad key", DRAFT).status_code == 422
    assert client.command("huge", {**DRAFT, "brief": "x" * 1024**2}).status_code == 422
    settings = client.app.state.settings
    for flag in ("ai_enabled", "ai_copilot_enabled"):
        client.app.state.settings = replace(settings, **{flag: False})
        disabled = client.command("create", DRAFT)
        assert disabled.status_code == 503 and disabled.json()["code"] == "AI_DISABLED"
    assert not repo.rows


def test_quota_reports_todays_usage_per_requester_and_live_banner_limit(api):
    client, repo, _, identity = api
    fresh = client.get(PATH + "/quota")
    assert fresh.status_code == 200 and fresh.headers["Cache-Control"] == "private, no-store"
    body = fresh.json()
    assert body["text"] == {"used": 0, "limit": 30, "remaining": 30}
    assert body["banner"] == {"used": 0, "limit": 5, "remaining": 5}
    assert body["resetAt"].endswith("T17:00:00Z")
    assert client.command("text-1", DRAFT).status_code == 202
    assert client.command("banner-1", BANNER).status_code == 202
    repo.limit = 3
    body = client.get(PATH + "/quota").json()
    assert body["text"] == {"used": 1, "limit": 30, "remaining": 29}
    assert body["banner"] == {"used": 1, "limit": 3, "remaining": 2}
    identity.principal = Principal("bob", "ORGANIZER")
    body = client.get(PATH + "/quota").json()
    assert body["text"]["used"] == body["banner"]["used"] == 0
    identity.principal = Principal("bob", "ATTENDEE")
    assert client.get(PATH + "/quota").status_code == 403


def test_banner_limits_reload_and_neuron_denials_create_no_job(api):
    client, repo, _, _ = api
    for index in range(5):
        assert client.command(f"banner-{index}", BANNER).status_code == 202
    denied = client.command("banner-six", BANNER)
    assert denied.status_code == 429 and int(denied.headers["Retry-After"]) > 0
    detail = denied.json()["details"][0]
    assert detail["reason"] == "BANNER_DAILY_LIMIT"
    # Organizer limits reset at midnight in Vietnam, 17:00 UTC.
    assert detail["resetAt"].endswith("T17:00:00Z")
    assert len(repo.rows) == len(repo.reservations) == 5
    repo.limit = 6
    repo.can_reserve = False
    denied = client.command("banner-six", BANNER)
    assert denied.status_code == 429
    assert denied.json()["details"][0] == {**detail, "reason": "IMAGE_SYSTEM_QUOTA",
                                          "scope": "SYSTEM"}
    assert len(repo.rows) == len(repo.banner_slots) == 5
    repo.can_reserve = True
    assert client.command("banner-six", BANNER).status_code == 202
    assert len(repo.rows) == len(repo.banner_slots) == 6
    assert repo.reservations[-1].amount == Decimal("625.2")
    payload, hold = service.split_job_input(next(iter(repo.inputs.values())))
    assert payload == BANNER | {"constraints": {}}
    assert hold == repo.reservations[0]


def test_openai_enabled_defers_neuron_reservation_to_worker(api):
    client, repo, _, _ = api
    app = client.app
    app.dependency_overrides[public_generations.service]().settings = replace(
        app.state.settings, ai_image_openai_enabled=True, openai_api_key=Secret("test-openai-key"),
    )
    repo.can_reserve = False
    assert client.command("banner", BANNER).status_code == 202
    assert not repo.reservations
    assert len(repo.banner_slots) == 1


def test_cancel_cas_replay_refund_and_owner_checks(api):
    client, repo, events, _ = api
    first = client.command("create", {**BANNER, "eventId": EVENT})
    assert first.status_code == 202
    generation_id = next(iter(repo.rows))
    suffix = f"/{generation_id}/cancel"
    events.allowed = False
    assert client.command("cancel", {"expectedVersion": 1}, suffix).status_code == 404
    events.allowed = True
    conflict = client.command("cancel", {"expectedVersion": 2}, suffix)
    assert conflict.status_code == 409 and conflict.json()["code"] == "VERSION_CONFLICT"
    body = {"expectedVersion": 1}
    success = client.command("cancel", body, suffix)
    assert success.status_code == 200
    assert success.json()["status"] == "CANCELLED" and success.json()["version"] == 2
    assert client.command("cancel", body, suffix).json() == success.json()
    assert not repo.inputs and not repo.banner_slots and not repo.reservations


def test_retry_requires_retained_retryable_input_and_creates_a_new_job(api):
    client, repo, events, _ = api
    client.command("create", {**DRAFT, "eventId": EVENT})
    original = next(iter(repo.rows))
    repo.rows[original].update(status="FAILED", version=3, retryable=True)
    suffix = f"/{original}/retry"
    body = {"expectedVersion": 3}
    first = client.command("retry", body, suffix)
    assert first.status_code == 202 and first.json()["retryOf"] == str(original)
    assert first.json()["id"] != str(original)
    assert first.headers["Location"] == f"{PATH}/{first.json()['id']}"
    assert client.command("retry", body, suffix).status_code == 200
    assert len(repo.text_slots) == 2
    events.allowed = False
    assert client.command("retry", body, suffix).status_code == 404
    events.allowed = True
    repo.inputs.pop(original)
    response = client.command("another", body, suffix)
    assert response.status_code == 410 and response.json()["code"] == "AI_ARTIFACT_EXPIRED"


def test_images_and_artifacts_require_requester_current_owner_and_live_ttl(api):
    client, repo, events, identity = api
    client.command("create", {**BANNER, "eventId": EVENT})
    gid = next(iter(repo.rows))
    iid = uuid4()
    url = f"{PATH}/{gid}"
    image_url = f"{url}/images/{iid}"
    repo.results[gid] = {
        "artifact": {"aiGenerated": True, "provider": "cloudflare", "images": [
            {"imageId": str(iid), "width": 1024, "height": 1024, "mimeType": "image/png"},
        ]},
        "assumptions": [], "missingFields": [], "warnings": [{"code": "SAFETY_FILTERED"}],
    }
    repo.images[gid, iid] = (b"png", "image/png")
    assert client.get(url).json()["artifact"] is None
    assert client.get(image_url).status_code == 404
    repo.rows[gid].update(status="SUCCEEDED", version=3)
    assert client.get(url).json()["artifact"]["images"][0]["url"] == image_url
    image = client.get(image_url)
    assert image.status_code == 200 and image.content == b"png"
    assert image.headers["content-type"] == "image/png"
    assert image.headers["cache-control"] == "private, no-store"
    conflict = client.command("cancel", {"expectedVersion": 3}, f"/{gid}/cancel")
    assert conflict.status_code == 409 and {"field": "status", "reason": "SUCCEEDED"} in (
        conflict.json()["details"]
    )
    identity.principal = Principal("mallory", "ORGANIZER")
    assert client.get(image_url).status_code == 404
    identity.principal = Principal("alice", "ORGANIZER")
    repo.rows[gid]["expires_at"] -= timedelta(days=2)
    assert client.get(url).status_code == client.get(image_url).status_code == 410
    events.allowed = False
    assert client.get(url).status_code == client.get(image_url).status_code == 404


def test_preview_is_organizer_only_and_does_not_charge(api):
    client, repo, _, identity = api
    body = {**DRAFT, "type": "EVENT_DRAFT", "locale": "vi-VN",
            "brief": "Sự kiện ngày 20/05/2030, từ 18h đến 21h tại Hội trường A"}
    response = client.post(PATH + "/preview", json=body)
    assert response.status_code == 200
    assert response.json()["eventFormat"] == "OFFLINE"
    assert response.json()["startDate"] == "2030-05-20T11:00:00+00:00"
    assert not repo.rows and not repo.text_slots and not repo.keys
    identity.principal = Principal("bob", "ATTENDEE")
    assert client.post(PATH + "/preview", json=body).status_code == 403
