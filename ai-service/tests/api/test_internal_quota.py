import json
import time
from dataclasses import replace
from datetime import UTC, datetime

import httpx
import jwt
import pytest
from app.config import Settings
from app.main import create_app
from app.security.jwks import JwksCache, get_jwks
from app.usage.quota import Decision
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient


@pytest.fixture
def api(monkeypatch):
    monkeypatch.setenv("AUTH_ISSUER", "issuer")
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(key.public_key()))
    jwk["kid"] = "test"
    cache = JwksCache("https://auth/jwks", transport=httpx.MockTransport(
        lambda request: httpx.Response(200, json={"keys": [jwk]})))
    app = create_app(Settings(ai_enabled=True, ai_chat_enabled=True))
    app.dependency_overrides[get_jwks] = lambda: cache

    def token(typ="service", sub="chat-service", aud="ai-service"):
        return jwt.encode({"iss": "issuer", "exp": time.time() + 300, "typ": typ,
                           "aud": aud, "sub": sub}, key, algorithm="RS256",
                          headers={"kid": "test"})

    return TestClient(app), token


def test_auth_validation_and_decisions(api, monkeypatch):
    client, token = api
    path = "/internal/v1/quota-checks"
    body = {"requesterRef": "user"}
    def call(tok=None, payload=body):
        headers = {"Authorization": "Bearer " + tok} if tok else {}
        return client.post(path, json=payload, headers=headers)
    for tok, status in [(None, 401), (token("access"), 401),
                        (token(sub="other"), 403), (token(aud="other"), 401)]:
        response = call(tok)
        assert response.status_code == status
        assert set(response.json()) == {"code", "message", "correlationId", "details"}
    auth = token()
    for invalid in ({}, {"requesterRef": ""}, {"requesterRef": "user", "role": "admin"}):
        assert call(auth, invalid).status_code == 422
    response = client.post(path, content=b"x" * (1024 * 1024 + 1),
                           headers={"Authorization": "Bearer " + auth})
    assert response.status_code == 422
    monkeypatch.setattr("app.api.internal_quota.check_quota", lambda settings, ref: Decision(True))
    assert call(auth).json() == {"allowed": True, "code": None, "reason": None,
                                 "retryAfterSeconds": None, "resetAt": None}
    for code, reason in [("AI_QUOTA_EXCEEDED", "DAILY_RUN_LIMIT"),
                         ("AI_QUOTA_EXCEEDED", "BURST_LIMIT"),
                         ("AI_CONCURRENCY_LIMIT", "USER_ACTIVE_LIMIT"),
                         ("AI_CONCURRENCY_LIMIT", "POOL_ACTIVE_LIMIT")]:
        decision = Decision(False, code, reason, 1, datetime(2026, 11, 18, tzinfo=UTC))
        monkeypatch.setattr(
            "app.api.internal_quota.check_quota", lambda settings, ref, decision=decision: decision
        )
        response = call(auth)
        assert response.status_code == 200
        assert response.json() == {"allowed": False, "code": code, "reason": reason,
                                   "retryAfterSeconds": 1, "resetAt": "2026-11-18T00:00:00Z"}


@pytest.mark.parametrize("flag", ["ai_enabled", "ai_chat_enabled"])
def test_disabled(api, flag):
    client, token = api
    client.app.state.settings = replace(client.app.state.settings, **{flag: False})
    response = client.post("/internal/v1/quota-checks", json={"requesterRef": "user"},
                           headers={"Authorization": "Bearer " + token()})
    assert (response.status_code, response.json()["code"]) == (503, "AI_DISABLED")


def test_database_unavailable(api):
    client, token = api
    response = client.post("/internal/v1/quota-checks", json={"requesterRef": "user"},
                           headers={"Authorization": "Bearer " + token()})
    assert (response.status_code, response.json()["code"]) == (503, "AI_SERVICE_UNAVAILABLE")
    assert set(response.json()) == {"code", "message", "correlationId", "details"}


def test_database_read_path(api, monkeypatch):
    client, token = api
    statements = []

    class Connection:
        def __enter__(self):
            return self

        def __exit__(self, *args):
            pass

        def execute(self, query, params=None):
            statements.append((query.strip(), params))
            return self

        def fetchone(self):
            if len(statements) == 2:
                return (30, 0, 0, None)
            return (0,)

    class Pool:
        def open(self, *, wait, timeout):
            assert wait and timeout == 2

        def connection(self, *, timeout):
            assert timeout == 2
            return Connection()

        def close(self):
            statements.append(("CLOSE", None))

    monkeypatch.setattr("app.api.internal_quota.create_pool", lambda settings: Pool())
    response = client.post("/internal/v1/quota-checks", json={"requesterRef": "user"},
                           headers={"Authorization": "Bearer " + token()})
    assert response.status_code == 200
    assert response.json()["reason"] == "DAILY_RUN_LIMIT"
    assert statements[0][0].startswith("SET LOCAL statement_timeout")
    assert all(query.startswith("SELECT") for query, _ in statements[1:-1])
    assert statements[-1][0] == "CLOSE"
