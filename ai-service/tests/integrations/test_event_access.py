import json
from uuid import uuid4

import httpx
import pytest
from app.config import Settings
from app.core.errors import AiError
from app.integrations.event_access import EventAccessClient


@pytest.mark.anyio
async def test_event_decisions_are_strict_and_uncached():
    event = uuid4()
    calls = []
    payload = {"eventId": str(event), "action": "KNOWLEDGE_MANAGE", "allowed": True,
               "reasonCode": None, "visibility": "PUBLIC", "ownerRef": "alice",
               "revision": "1", "checkedAt": "2026-11-18T00:00:00Z"}

    class Tokens:
        async def get_token(self, audience, scope):
            assert (audience, scope) == ("event-service", "event:access-decision")
            return "token"

    def handler(request):
        calls.append(request)
        return httpx.Response(200, json=payload)

    client = EventAccessClient(Settings(event_internal_url="http://event"), Tokens(),
                               httpx.MockTransport(handler))
    assert await client.manage(event, "alice")
    assert await client.manage(event, "alice")
    assert len(calls) == 2
    payload["unexpected"] = "value"
    with pytest.raises(AiError) as exc:
        await client.manage(event, "alice")
    assert exc.value.http_status == 503


@pytest.mark.anyio
async def test_public_decision_request_and_fail_closed():
    event = uuid4()
    payload = {"eventId": str(event), "action": "RAG_READ_PUBLIC", "allowed": True,
               "reasonCode": None, "visibility": "PUBLIC", "ownerRef": None,
               "revision": "42", "checkedAt": "2026-11-18T00:00:00Z"}

    class Tokens:
        async def get_token(self, audience, scope):
            return "token"

    def handler(request):
        assert json.loads(request.content) == {"eventId": str(event), "action": "RAG_READ_PUBLIC"}
        return httpx.Response(200, json=payload)

    client = EventAccessClient(Settings(event_internal_url="http://event"), Tokens(),
                               httpx.MockTransport(handler))
    result = await client.read_public(event)
    assert result.allowed and result.revision == "42"
    payload["visibility"] = "NOT_PUBLIC"
    with pytest.raises(AiError):
        await client.read_public(event)
    payload.update(allowed=False, reasonCode="NOT_AVAILABLE", ownerRef="alice")
    with pytest.raises(AiError):
        await client.read_public(event)


@pytest.mark.anyio
async def test_copilot_owner_is_strict_and_uncached():
    event = uuid4()
    actor = str(uuid4())
    payload = {"eventId": str(event), "action": "COPILOT_CONTEXT", "allowed": True,
               "reasonCode": None, "visibility": "NOT_PUBLIC", "ownerRef": actor,
               "revision": "1", "checkedAt": "2026-11-18T00:00:00Z"}
    calls = []

    class Tokens:
        async def get_token(self, audience, scope):
            assert (audience, scope) == ("event-service", "event:access-decision")
            return "token"

    def handler(request):
        calls.append(request)
        assert request.method == "POST"
        assert request.url.path == "/api/v1/internal/ai-read/event-access-decisions"
        assert request.headers["Authorization"] == "Bearer token"
        assert json.loads(request.content) == {
            "eventId": str(event), "action": "COPILOT_CONTEXT", "actingUserRef": actor,
        }
        if payload is None:
            raise httpx.ReadTimeout("Event decision timed out", request=request)
        return httpx.Response(200, json=payload)

    client = EventAccessClient(Settings(event_internal_url="http://event"), Tokens(),
                               httpx.MockTransport(handler))
    assert await client.copilot_owner(event, actor) is True
    for reason in ("NOT_OWNER", "NOT_AVAILABLE"):
        payload.update(allowed=False, reasonCode=reason, ownerRef=None, revision="0")
        assert await client.copilot_owner(event, actor) is False

    for invalid_owner in (None, str(uuid4())):
        payload.update(allowed=True, reasonCode=None, ownerRef=invalid_owner, revision="2")
        with pytest.raises(AiError) as exc:
            await client.copilot_owner(event, actor)
        assert (exc.value.code, exc.value.http_status) == ("AI_PROVIDER_UNAVAILABLE", 503)

    payload = None
    with pytest.raises(AiError) as exc:
        await client.copilot_owner(event, actor)
    assert (exc.value.code, exc.value.http_status) == ("AI_PROVIDER_UNAVAILABLE", 503)
    assert len(calls) == 6
