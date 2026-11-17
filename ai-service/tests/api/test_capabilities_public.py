from app.config import Settings
from app.main import create_app
from app.security.jwks import get_jwks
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
        assert feature == {"enabled": False, "reasonCode": "FEATURE_DISABLED"}
