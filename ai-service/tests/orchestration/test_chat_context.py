from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from uuid import uuid4

import httpx
import pytest
from app.orchestration.chat_context import ChatContextSource
from app.providers.errors import PermanentProviderError, TransientProviderError


@pytest.fixture
def anyio_backend():
    return "asyncio"


class Tokens:
    async def get_token(self, audience, scope):
        assert (audience, scope) == ("chat-service", "ai:context:read")
        return "service-token"


def run():
    return SimpleNamespace(id=uuid4(), source_message_id=uuid4(),
                           deadline_at=datetime.now(UTC) + timedelta(seconds=30))


def payload():
    return {"conversationId": "conversation", "contextRevision": 1,
            "accessVersion": 1, "contextRefs": [], "messages": [
                {"id": "private-id", "role": "user", "body": "hello"},
                {"id": "other-id", "role": "assistant", "body": "hi"}]}


@pytest.mark.anyio
async def test_request_and_provider_messages():
    item = run()

    def handler(request):
        import json
        assert request.url.path == "/internal/v1/ai-context"
        assert request.headers["Authorization"] == "Bearer service-token"
        assert json.loads(request.content) == {"runId": str(item.id),
            "sourceMessageId": str(item.source_message_id), "maxMessages": 20,
            "maxInputTokens": 12000}
        return httpx.Response(200, json=payload())

    source = ChatContextSource("http://chat", Tokens(), transport=httpx.MockTransport(handler))
    context = await source.messages(item)
    assert context.messages == [{"role": "user", "content": "hello"},
                                {"role": "assistant", "content": "hi"}]
    assert context.context_refs == []
    assert context.access_version == 1


@pytest.mark.anyio
@pytest.mark.parametrize("status,error,code", [
    (401, PermanentProviderError, "AI_CONTEXT_REVOKED"),
    (403, PermanentProviderError, "AI_CONTEXT_REVOKED"),
    (404, PermanentProviderError, "AI_CONTEXT_REVOKED"),
    (409, PermanentProviderError, "AI_CONTEXT_REVOKED"),
    (400, PermanentProviderError, "AI_PROVIDER_UNAVAILABLE"),
    (500, TransientProviderError, "AI_PROVIDER_UNAVAILABLE"),
])
async def test_statuses(status, error, code):
    source = ChatContextSource("http://chat", Tokens(), transport=httpx.MockTransport(
        lambda request: httpx.Response(status)))
    with pytest.raises(error) as exc:
        await source.messages(run())
    assert exc.value.code == code


@pytest.mark.anyio
@pytest.mark.parametrize("failure", [httpx.ConnectError("offline"), httpx.ReadTimeout("timeout")])
async def test_transport_failure(failure):
    def handler(request):
        raise failure
    source = ChatContextSource("http://chat", Tokens(), transport=httpx.MockTransport(handler))
    with pytest.raises(TransientProviderError):
        await source.messages(run())


@pytest.mark.anyio
async def test_malformed_response():
    data = payload()
    data["messages"][0]["role"] = "system"
    source = ChatContextSource("http://chat", Tokens(), transport=httpx.MockTransport(
        lambda request: httpx.Response(200, json=data)))
    with pytest.raises(PermanentProviderError) as exc:
        await source.messages(run())
    assert exc.value.code == "AI_PROVIDER_UNAVAILABLE"
