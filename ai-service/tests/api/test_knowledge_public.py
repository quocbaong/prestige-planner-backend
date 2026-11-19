from uuid import uuid4

import pytest
from app.api import public_knowledge as api
from app.config import Settings
from app.core.errors import AiError
from app.knowledge.lifecycle import MutationResult
from app.main import create_app
from app.security.user_auth import Principal, require_user
from fastapi.testclient import TestClient
from tests.knowledge.test_lifecycle_postgres import database  # noqa: F401


@pytest.fixture
def setup(monkeypatch):
    app = create_app(Settings(ai_enabled=True, ai_knowledge_enabled=True))
    doc_id, event_id, job_id = uuid4(), uuid4(), uuid4()
    record = {"id": doc_id, "scope": "EVENT_PUBLIC", "owner_ref": "alice", "event_id": event_id}

    class Events:
        allowed = True

        async def manage(self, event, actor):
            if self.allowed is None:
                raise AiError("AI_PROVIDER_UNAVAILABLE", 503, "Event unavailable")
            return self.allowed

    class Domain:
        replay = False
        conflict = False
        items = []

        def create_document(self, **kwargs):
            if self.conflict:
                raise AiError("IDEMPOTENCY_CONFLICT", 409, "Conflict")
            return MutationResult({"id": doc_id}, self.replay)

        def reindex(self, **kwargs):
            return MutationResult({"jobId": job_id}, self.replay)

        def get_job(self, job):
            return {"id": job_id, "document_id": doc_id, "document_version": 1,
                    "state": "QUEUED"}

        def list(self, **kwargs):
            return {"items": self.items, "nextCursor": None, "hasMore": False}

    events, lifecycle = Events(), Domain()
    app.dependency_overrides[require_user] = lambda: Principal("alice", "ORGANIZER")
    app.dependency_overrides[api.domain] = lambda: lifecycle
    app.dependency_overrides[api.event_client] = lambda: events
    monkeypatch.setattr(api, "metadata", lambda *args, **kwargs: record)
    monkeypatch.setattr(api, "detail", lambda *args, **kwargs: {"id": str(doc_id), "version": 2})
    return app, events, lifecycle, doc_id, event_id, job_id


def test_organizer_denied_or_unavailable(setup):
    app, events, _, doc, _, _ = setup
    client = TestClient(app)
    events.allowed = False
    response = client.get(f"/api/v1/ai/knowledge/documents/{doc}")
    assert response.status_code == 404 and response.json()["code"] == "RESOURCE_NOT_FOUND"
    events.allowed = None
    assert client.get(f"/api/v1/ai/knowledge/documents/{doc}").status_code == 503


@pytest.mark.parametrize("role", ["ATTENDEE", "VENDOR"])
@pytest.mark.parametrize("method,path", [
    ("get", "/documents"), ("post", "/documents"),
    ("get", "/documents/00000000-0000-4000-8000-000000000001"),
    ("post", "/documents/00000000-0000-4000-8000-000000000001/versions"),
    ("post", "/documents/00000000-0000-4000-8000-000000000001/versions/1/submit"),
    ("post", "/documents/00000000-0000-4000-8000-000000000001/versions/1/review"),
    ("post", "/documents/00000000-0000-4000-8000-000000000001/versions/1/activate"),
    ("post", "/documents/00000000-0000-4000-8000-000000000001/versions/1/withdraw"),
    ("post", "/documents/00000000-0000-4000-8000-000000000001/reindex"),
    ("delete", "/documents/00000000-0000-4000-8000-000000000001?expectedVersion=1"),
    ("get", "/jobs/00000000-0000-4000-8000-000000000001"),
])
def test_other_roles_forbidden(setup, role, method, path):
    app, *_ = setup
    app.dependency_overrides[require_user] = lambda: Principal("alice", role)
    response = TestClient(app).request(method, "/api/v1/ai/knowledge" + path,
                                       headers={"Idempotency-Key": "key"}, json={})
    assert response.status_code == 403


def test_create_replay_and_reindex_location(setup):
    app, _, lifecycle, doc, event, job = setup
    client = TestClient(app)
    body = {"title": "title", "text": "content", "locale": "vi-VN",
            "scope": "EVENT_PUBLIC", "sourceType": "EVENT_FAQ", "eventId": str(event)}
    headers = {"Idempotency-Key": "key"}
    first = client.post("/api/v1/ai/knowledge/documents", json=body, headers=headers)
    lifecycle.replay = True
    replay = client.post("/api/v1/ai/knowledge/documents", json=body, headers=headers)
    assert (first.status_code, replay.status_code) == (201, 200)
    assert first.json() == replay.json() == {"id": str(doc), "version": 2}
    lifecycle.conflict = True
    assert client.post("/api/v1/ai/knowledge/documents", json=body,
                       headers=headers).status_code == 409
    lifecycle.replay = False
    response = client.post(f"/api/v1/ai/knowledge/documents/{doc}/reindex",
                           json={"documentVersion": 1, "expectedVersion": 1}, headers=headers)
    assert response.status_code == 202
    assert response.headers["location"] == f"/api/v1/ai/knowledge/jobs/{job}"


def test_summary_whitelist(setup):
    app, _, lifecycle, _, _, _ = setup
    app.dependency_overrides[require_user] = lambda: Principal("admin", "ADMIN")
    fields = ("id", "title", "sourceType", "scope", "eventId", "documentVersion", "version",
              "approvalStatus", "indexStatus", "isActive", "effectiveFrom", "effectiveTo",
              "locale", "createdAt", "updatedAt", "review")
    lifecycle.items = [{**dict.fromkeys(fields), "ownerRef": "hidden", "text": "hidden",
                        "checksum": "hidden", "reviewReason": "hidden", "excerpt": "hidden",
                        "scope": "EVENT_OWNER_ONLY"}]
    response = TestClient(app).get("/api/v1/ai/knowledge/documents")
    assert response.status_code == 200
    assert set(response.json()["items"][0]) == set(fields)


def test_admin_cannot_read_private_document(setup, monkeypatch):
    app, _, _, doc, event, _ = setup
    app.dependency_overrides[require_user] = lambda: Principal("admin", "ADMIN")
    monkeypatch.setattr(api, "metadata", lambda *args, **kwargs: {
        "id": doc, "scope": "EVENT_OWNER_ONLY", "owner_ref": "alice", "event_id": event})
    client = TestClient(app)
    for suffix in ("", "?documentVersion=1"):
        response = client.get(f"/api/v1/ai/knowledge/documents/{doc}{suffix}")
        assert response.status_code == 404 and response.json()["code"] == "RESOURCE_NOT_FOUND"


@pytest.mark.integration
def test_real_domain_replay_returns_current_state(database):  # noqa: F811
    settings = Settings(ai_enabled=True, ai_knowledge_enabled=True)
    app = create_app(settings)
    app.dependency_overrides[require_user] = lambda: Principal("admin", "ADMIN")
    app.dependency_overrides[api.domain] = lambda: api.KnowledgeLifecycle(database, settings)
    client = TestClient(app)
    body = {"title": "title", "text": "content", "locale": "vi-VN",
            "scope": "PLATFORM_PUBLIC", "sourceType": "PLATFORM_FAQ"}
    url = "/api/v1/ai/knowledge/documents"
    headers = {"Idempotency-Key": "first"}
    first = client.post(url, json=body, headers=headers)
    assert first.status_code == 201
    doc = first.json()["id"]
    submit = client.post(f"{url}/{doc}/versions/1/submit", json={"expectedVersion": 1},
                         headers={"Idempotency-Key": "submit"})
    assert submit.status_code == 200
    replay = client.post(url, json=body, headers=headers)
    assert replay.status_code == 200
    assert replay.json()["id"] == doc
    assert replay.json()["approvalStatus"] == "PENDING_REVIEW"
    assert replay.json()["version"] == 2
    conflict = client.post(url, json={**body, "text": "different"}, headers=headers)
    assert conflict.status_code == 409 and conflict.json()["code"] == "IDEMPOTENCY_CONFLICT"
    stale = client.post(f"{url}/{doc}/versions/1/submit", json={"expectedVersion": 1},
                        headers={"Idempotency-Key": "stale"})
    assert stale.status_code == 409 and stale.json()["code"] == "VERSION_CONFLICT"


@pytest.mark.integration
def test_real_organizer_list_filters_lost_event_access(database):  # noqa: F811
    settings = Settings(ai_enabled=True, ai_knowledge_enabled=True)
    app = create_app(settings)
    service = api.KnowledgeLifecycle(database, settings)
    event = uuid4()
    service.create_document(actor="alice", key="create", title="title", text="content",
                            locale="vi-VN", scope="EVENT_PUBLIC", source_type="EVENT_FAQ",
                            event_id=event, owner_ref="alice")

    class Events:
        allowed = True

        async def manage(self, event_id, actor):
            assert event_id == event and actor == "alice"
            return self.allowed

    events = Events()
    app.dependency_overrides[require_user] = lambda: Principal("alice", "ORGANIZER")
    app.dependency_overrides[api.domain] = lambda: service
    app.dependency_overrides[api.event_client] = lambda: events
    client = TestClient(app)
    url = "/api/v1/ai/knowledge/documents?limit=1"
    assert len(client.get(url).json()["items"]) == 1
    events.allowed = False
    assert client.get(url).json()["items"] == []
