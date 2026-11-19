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
    import json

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
