import json
import time
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import jwt
import pytest
from app.config import Settings
from app.core.errors import AiError
from app.main import create_app
from app.security.jwks import JwksCache, get_jwks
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
    saved = {}

    def fake(request, function, *args):
        if function.__name__ == "dispatch":
            actor, idem, body, settings = args
            if idem in saved:
                if saved[idem][0] != body:
                    raise AiError("IDEMPOTENCY_CONFLICT", 409, "Conflict")
                return 200, saved[idem][1]
            result = {"runId": body["runId"], "status": "QUEUED", "version": 1}
            saved[idem] = (body, result)
            return 202, result
        return {"runId": str(args[-1] if function.__name__ == "get_run" else args[-2]),
                "executionStatus": "SUCCEEDED", "executionVersion": 2,
                "deliveryStatus": "PENDING"}

    monkeypatch.setattr("app.api.internal_runs.repository_call", fake)

    def token(typ="service", sub="chat-service"):
        return jwt.encode({"iss": "issuer", "exp": time.time() + 300, "typ": typ,
                           "aud": "ai-service", "sub": sub}, key, algorithm="RS256",
                          headers={"kid": "test"})

    return TestClient(app), token, saved


def body():
    return {"schemaVersion": 1, "runId": str(uuid4()), "turnId": str(uuid4()), "attempt": 1,
            "conversationId": str(uuid4()), "sourceMessageId": str(uuid4()),
            "requesterRef": "user", "feature": "chat", "contextRefs": [],
            "authorizationMode": "PUBLIC_RAG", "authorizationRef": None,
            "deadlineAt": (datetime.now(UTC) + timedelta(seconds=60)).isoformat(),
            "promptConfigRef": "v1",
            "correlationId": "correlation", "causationId": "cause"}


def test_dispatch_auth_and_validation(api):
    client, token, saved = api
    data = body()
    headers = {"Idempotency-Key": "chat-run:" + data["runId"]}
    assert client.post("/internal/v1/runs", json=data, headers=headers).status_code == 401
    assert client.post("/internal/v1/runs", json=data, headers=headers | {
        "X-Service-Token": "legacy"}).status_code == 401
    for typ, sub, status in [("access", "chat-service", 401), ("service", "other", 403)]:
        response = client.post("/internal/v1/runs", json=data, headers=headers | {
            "Authorization": "Bearer " + token(typ, sub)})
        assert response.status_code == status
    headers["Authorization"] = "Bearer " + token()
    first = client.post("/internal/v1/runs", json=data, headers=headers)
    replay = client.post("/internal/v1/runs", json=data, headers=headers)
    assert (first.status_code, replay.status_code, first.json()) == (202, 200, replay.json())
    assert len(saved) == 1
    conflict = client.post("/internal/v1/runs", json=data | {"feature": "other"}, headers=headers)
    assert (conflict.status_code, conflict.json()["code"]) == (409, "IDEMPOTENCY_CONFLICT")
    for changes in ({"unknown": "x"}, {"contextRefs": [{"type": "EVENT", "eventId": ""}]},
                    {"contextRefs": [{"type": "EVENT", "eventId": "a"}] * 2},
                    {"authorizationRef": "unexpected"}):
        result = client.post("/internal/v1/runs", json=data | changes, headers=headers)
        assert (result.status_code, result.json()["code"]) == (422, "AI_INPUT_INVALID")
    assert client.post("/internal/v1/runs", json=data, headers=headers | {
        "Idempotency-Key": "wrong"}).status_code == 422
    assert client.post("/internal/v1/runs", json=data | {"authorizationMode": "DELEGATED",
        "authorizationRef": "ref"}, headers=headers).status_code == 403


def test_get_and_cancel_contract(api):
    client, token, _ = api
    run_id = str(uuid4())
    headers = {"Authorization": "Bearer " + token(), "Idempotency-Key": "cancel:1"}
    state = client.get("/internal/v1/runs/" + run_id, headers=headers).json()
    assert set(state) == {"runId", "executionStatus", "executionVersion", "deliveryStatus"}
    assert state == {"runId": run_id, "executionStatus": "SUCCEEDED", "executionVersion": 2,
                     "deliveryStatus": "PENDING"}
    path = "/internal/v1/runs/" + run_id + "/cancel"
    for data in ({"reason": "x"}, {"expectedVersion": 2}):
        response = client.post(path, json=data, headers=headers)
        assert (response.status_code, response.json()["code"]) == (422, "AI_INPUT_INVALID")
    assert client.post(path, json={"reason": "x", "expectedVersion": 2},
                       headers=headers).json() == state


@pytest.mark.parametrize("flag", ["ai_enabled", "ai_chat_enabled"])
def test_dispatch_disabled(api, flag):
    client, token, _ = api
    client.app.state.settings = replace(client.app.state.settings, **{flag: False})
    data = body()
    response = client.post("/internal/v1/runs", json=data, headers={
        "Authorization": "Bearer " + token(), "Idempotency-Key": "chat-run:" + data["runId"]})
    assert (response.status_code, response.json()["code"]) == (503, "AI_DISABLED")


def test_dispatch_deadline_limit(api):
    client, token, saved = api
    data = body()
    headers = {"Authorization": "Bearer " + token(), "Idempotency-Key": "chat-run:" + data["runId"]}
    too_late = data | {"deadlineAt": (datetime.now(UTC) + timedelta(seconds=120)).isoformat()}
    response = client.post("/internal/v1/runs", json=too_late, headers=headers)
    assert (response.status_code, response.json()["code"]) == (422, "AI_INPUT_INVALID")
    assert response.json()["details"][0]["field"] == "deadlineAt"
    assert not saved
    assert client.post("/internal/v1/runs", json=data, headers=headers).status_code == 202


def test_delegated_dispatch_feature_and_reference(api):
    client, token, saved = api
    client.app.state.settings = replace(client.app.state.settings, ai_personal_tools_enabled=True)
    data = body() | {"authorizationMode": "DELEGATED", "authorizationRef": "ref"}
    headers = {"Authorization": "Bearer " + token(), "Idempotency-Key": "chat-run:" + data["runId"]}
    assert client.post("/internal/v1/runs", json=data, headers=headers).status_code == 403
    assert client.post("/internal/v1/runs", json=data | {"feature": "AI_CHAT",
                       "authorizationRef": None}, headers=headers).status_code == 422
    assert not saved
    assert client.post("/internal/v1/runs", json=data | {"feature": "AI_CHAT"},
                       headers=headers).status_code == 202
