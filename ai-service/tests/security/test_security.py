import asyncio
import json
import time
from typing import Annotated

import httpx
import jwt
import pytest
from app.config import Secret, Settings
from app.core.errors import AiError
from app.main import create_app
from app.security.jwks import JwksCache, get_jwks
from app.security.redaction import redact_fields
from app.security.service_auth import require_service
from app.security.service_token_client import ServiceTokenClient
from app.security.user_auth import require_user
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi import Depends
from fastapi.testclient import TestClient


def test_authentication(monkeypatch):
    monkeypatch.setenv("AUTH_ISSUER", "issuer")
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(key.public_key()))
    jwk["kid"] = "one"
    calls = []

    def handler(request):
        calls.append(request)
        return httpx.Response(200, json={"keys": [jwk]})

    cache = JwksCache("https://auth/jwks", transport=httpx.MockTransport(handler))
    app = create_app(Settings())
    app.dependency_overrides[get_jwks] = lambda: cache

    @app.get("/user")
    async def user(principal: Annotated[object, Depends(require_user)]):
        return {"userId": principal.userId}

    service_dependency = require_service(["chat-service"])

    @app.get("/service")
    async def service(principal: Annotated[dict, Depends(service_dependency)]):
        return {"sub": principal["sub"]}

    def token(**changes):
        claims = {"iss": "issuer", "exp": time.time() + 300, "typ": "access",
                  "userId": "user", "role": "ATTENDEE"}
        return jwt.encode(claims | changes, key, algorithm="RS256", headers={"kid": "one"})

    client = TestClient(app)

    def call(path, value):
        return client.get(path, headers={"Authorization": "Bearer " + value})

    assert call("/user", token()).status_code == 200
    for changes in ({"typ": "service"}, {"typ": "delegated_access"}, {"iss": "other"},
                    {"exp": time.time() - 1}, {"userId": ""}):
        response = call("/user", token(**changes))
        assert (response.status_code, response.json()["code"]) == (401, "AUTHENTICATION_REQUIRED")
    assert call("/user", jwt.encode({}, "", algorithm="none")).status_code == 401
    claims = {"typ": "service", "aud": "ai-service", "sub": "chat-service"}
    assert call("/service", token(**claims)).status_code == 200
    for change in ({"aud": "other"}, {"sub": "other"}, {"typ": "access"},
                   {"typ": "delegated_access"}, {"aud": ["ai-service", "other"]}):
        response = call("/service", token(**(claims | change)))
        assert response.status_code in (401, 403)
        assert set(response.json()) == {"code", "message", "correlationId", "details"}
    assert client.get("/service", headers={"X-Service-Token": "legacy"}).status_code == 401
    unknown = jwt.encode({"iss": "issuer", "exp": time.time() + 60}, key,
                         algorithm="RS256", headers={"kid": "unknown"})
    assert call("/user", unknown).status_code == 401
    assert len(calls) == 2

    def fail(request):
        raise httpx.ConnectError("unavailable", request=request)

    cache.transport = httpx.MockTransport(fail)
    response = call("/user", unknown)
    assert (response.status_code, response.json()["code"]) == (503, "AUTH_UNAVAILABLE")


def test_token_client(caplog):
    calls = []

    def handler(request):
        calls.append(json.loads(request.content))
        return httpx.Response(200, json={"access_token": "secret-token", "token_type": "Bearer",
                                         "expires_in": 60})

    transport = httpx.MockTransport(handler)
    settings = Settings(
        auth_internal_url="https://auth", service_client_secret_ai_service=Secret("key")
    )
    client = ServiceTokenClient(settings, transport=transport)

    async def run():
        assert await client.get_token("chat-service", "ai:context:read") == "secret-token"
        assert await client.get_token("chat-service", "ai:context:read") == "secret-token"
        client._cache.clear()
        await client.get_token("chat-service", "ai:context:read")
        missing = ServiceTokenClient(
            Settings(auth_internal_url="https://auth"), transport=transport
        )
        with pytest.raises(AiError):
            await missing.get_token("chat-service")

    asyncio.run(run())
    assert len(calls) == 2
    assert calls[0]["scope"] == "ai:context:read"
    assert "secret-token" not in caplog.text
    assert redact_fields({"Authorization": "secret-token", "nested": {"prompt": "private"}}) == {
        "Authorization": "[REDACTED]", "nested": {"prompt": "[REDACTED]"}}
