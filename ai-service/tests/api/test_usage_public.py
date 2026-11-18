from contextlib import contextmanager
from decimal import Decimal

from app.config import Settings
from app.main import create_app
from app.security.user_auth import Principal, require_user
from fastapi.testclient import TestClient


def test_usage_validation_and_aggregation(monkeypatch):
    app = create_app(Settings(ai_quota_daily=3))
    app.dependency_overrides[require_user] = lambda: Principal("alice", "ATTENDEE")

    class Pool:
        def __enter__(self):
            return self

        def __exit__(self, *args):
            pass

        @contextmanager
        def connection(self):
            yield object()

    monkeypatch.setattr("app.api.public_usage.create_pool", lambda settings: Pool())
    calls = []

    def usage(connection, user, start, end):
        calls.append(user)
        return (Decimal("0"), Decimal("0"), 0, 0, 0), 0

    monkeypatch.setattr("app.api.public_usage.my_usage", usage)
    client = TestClient(app)
    base = "/api/v1/ai/usage/me"
    response = client.get(base)
    assert response.status_code == 200 and calls == ["alice"]
    assert response.json()["estimatedCost"] == "0"
    assert response.json()["requestCount"] == 0
    assert response.json()["remainingRuns"] == 3
    assert client.get(base, params={"period": "WEEK"}).json()["code"] == "AI_INPUT_INVALID"
    assert client.get(base, params={"userId": "bob"}).status_code == 422
    params = {"from": "2026-01-01T00:00:00Z", "to": "2026-02-02T00:00:00Z"}
    assert client.get("/api/v1/ai/admin/usage", params=params).status_code == 403
    app.dependency_overrides[require_user] = lambda: Principal("admin", "ADMIN")
    assert client.get("/api/v1/ai/admin/usage", params=params).status_code == 422
    params["to"] = "2026-01-02T00:00:00Z"
    monkeypatch.setattr("app.api.public_usage.aggregates", lambda *args: [
        ("chat", "gemini", Decimal("1"), Decimal("0.5"), 1, 2, 3, 4)
    ])
    item = client.get("/api/v1/ai/admin/usage", params=params).json()["items"][0]
    assert "prompt" not in str(item).lower()
