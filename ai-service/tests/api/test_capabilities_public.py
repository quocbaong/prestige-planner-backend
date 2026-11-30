from dataclasses import replace

import pytest
from app.config import Secret, Settings
from app.main import create_app
from app.security.jwks import get_jwks
from app.security.user_auth import Principal, require_user
from fastapi.testclient import TestClient


def test_capabilities_auth_and_shape():
    app = create_app(Settings())

    class Jwks:
        async def verify(self, token, issuer):
            return {"typ": token, "userId": "alice", "role": "ATTENDEE"}

    app.dependency_overrides[get_jwks] = lambda: Jwks()
    client = TestClient(app)
    url = "/api/v1/ai/capabilities"
    assert client.get(url).status_code == 401
    assert client.get(url, headers={"Authorization": "Bearer service"}).status_code == 401
    body = client.get(url, headers={"Authorization": "Bearer access"}).json()
    assert len(body["features"]) == 11
    assert body["features"]["personalTools"] == {
        "enabled": False, "reasonCode": "FEATURE_DISABLED"
    }
    assert body["limits"] == {"messageMaxChars": 4000, "briefMaxChars": 8000,
                              "maxActiveRunsPerUser": 2, "pollingInitialMs": 2000,
                              "pollingMaxMs": 10000}


def test_chat_disabled_without_context_even_when_worker_live(monkeypatch):
    from app.config import Secret
    from app.security.user_auth import Principal, require_user

    app = create_app(Settings(ai_enabled=True, ai_chat_enabled=True, gemini_api_key=Secret("test")))
    app.dependency_overrides[require_user] = lambda: Principal("alice", "ATTENDEE")
    for worker in (False, True):
        monkeypatch.setattr("app.api.public_capabilities.dependency_status",
                            lambda settings, worker=worker: (True, worker))
        feature = TestClient(app).get("/api/v1/ai/capabilities").json()["features"]["aiChat"]
        assert feature == {"enabled": False, "reasonCode": "AI_PROVIDER_UNAVAILABLE"}


@pytest.mark.parametrize("changes,dependencies,enabled,reason", [
    ({}, (True, True), True, None),
    ({"ai_enabled": False}, (True, True), False, "FEATURE_DISABLED"),
    ({"ai_chat_enabled": False}, (True, True), False, "FEATURE_DISABLED"),
    ({"gemini_api_key": Secret()}, (True, True), False, "AI_PROVIDER_UNAVAILABLE"),
    ({"chat_internal_url": ""}, (True, True), False, "AI_PROVIDER_UNAVAILABLE"),
    ({"auth_internal_url": ""}, (True, True), False, "AI_PROVIDER_UNAVAILABLE"),
    ({"service_client_secret_ai_service": Secret()}, (True, True), False,
     "AI_PROVIDER_UNAVAILABLE"),
    ({}, (False, False), False, "AI_PROVIDER_UNAVAILABLE"),
    ({}, (True, False), False, "AI_PROVIDER_UNAVAILABLE"),
])
def test_chat_dependencies(monkeypatch, changes, dependencies, enabled, reason):
    settings = Settings(ai_enabled=True, ai_chat_enabled=True, gemini_api_key=Secret("test"),
                        chat_internal_url="http://chat", auth_internal_url="http://auth",
                        service_client_secret_ai_service=Secret("test"))
    app = create_app(replace(settings, **changes))
    app.dependency_overrides[require_user] = lambda: Principal("alice", "ATTENDEE")
    monkeypatch.setattr("app.api.public_capabilities.dependency_status", lambda _: dependencies)
    feature = TestClient(app).get("/api/v1/ai/capabilities").json()["features"]["aiChat"]
    assert feature == {"enabled": enabled, "reasonCode": reason}


@pytest.mark.parametrize("role,ready,enabled,reason", [
    ("ADMIN", True, True, None),
    ("ORGANIZER", True, True, None),
    ("ATTENDEE", True, False, "FEATURE_DISABLED"),
    ("ADMIN", False, False, "AI_PROVIDER_UNAVAILABLE"),
])
def test_knowledge_capability(monkeypatch, role, ready, enabled, reason):
    app = create_app(Settings(ai_enabled=True, ai_knowledge_enabled=True))
    app.dependency_overrides[require_user] = lambda: Principal("alice", role)
    monkeypatch.setattr("app.api.public_capabilities.dependency_status", lambda _: (ready, False))
    feature = TestClient(app).get("/api/v1/ai/capabilities").json()["features"]["knowledge"]
    assert feature == {"enabled": enabled, "reasonCode": reason}


@pytest.mark.parametrize("rag,key,worker,enabled,reason", [
    (True, True, True, True, None),
    (False, True, True, False, "FEATURE_DISABLED"),
    (True, False, True, False, "AI_PROVIDER_UNAVAILABLE"),
    (True, True, False, False, "AI_PROVIDER_UNAVAILABLE"),
])
def test_rag_capability(monkeypatch, rag, key, worker, enabled, reason):
    settings = Settings(ai_enabled=True, ai_chat_enabled=True, ai_rag_enabled=rag,
                        deepseek_api_key=Secret("test"),
                        gemini_api_key=Secret("test" if key else ""),
                        chat_internal_url="http://chat", auth_internal_url="http://auth",
                        service_client_secret_ai_service=Secret("test"))
    app = create_app(settings)
    app.dependency_overrides[require_user] = lambda: Principal("alice", "ATTENDEE")
    monkeypatch.setattr("app.api.public_capabilities.dependency_status", lambda _: (True, worker))
    feature = TestClient(app).get("/api/v1/ai/capabilities").json()["features"]["rag"]
    assert feature == {"enabled": enabled, "reasonCode": reason}


@pytest.mark.parametrize("ai,copilot,role,provider,ready,reason", [
    (True, True, "ORGANIZER", True, True, None),
    (True, True, "ATTENDEE", True, True, "ROLE_NOT_SUPPORTED"),
    (False, True, "ORGANIZER", True, True, "FEATURE_DISABLED"),
    (True, False, "ORGANIZER", True, True, "FEATURE_DISABLED"),
    (True, True, "ORGANIZER", False, True, "AI_PROVIDER_UNAVAILABLE"),
    (True, True, "ORGANIZER", True, False, "AI_PROVIDER_UNAVAILABLE"),
])
def test_copilot_capability(monkeypatch, ai, copilot, role, provider, ready, reason):
    settings = Settings(ai_enabled=ai, ai_copilot_enabled=copilot,
                        deepseek_api_key=Secret("test" if provider else ""))
    app = create_app(settings)
    app.dependency_overrides[require_user] = lambda: Principal("alice", role)
    monkeypatch.setattr("app.api.public_capabilities.dependency_status", lambda _: (ready, False))
    features = TestClient(app).get("/api/v1/ai/capabilities").json()["features"]
    assert features["copilot"] == {"enabled": reason is None, "reasonCode": reason}
    assert features["aiChat"] == {"enabled": False, "reasonCode": "FEATURE_DISABLED"}

