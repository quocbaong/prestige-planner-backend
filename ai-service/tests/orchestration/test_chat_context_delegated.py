import json
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from uuid import uuid4

import httpx
import pytest
from app.config import Secret
from app.orchestration.chat_context import ChatContextSource
from app.providers.errors import PermanentProviderError


@pytest.fixture
def anyio_backend():
    return "asyncio"


class Tokens:
    async def get_token(self, audience, scope):
        assert (audience, scope) == ("chat-service", "ai:context:read")
        return "service-token"


class Grants:
    async def issue(self, ref, run_id, audience, scopes, deadline):
        assert ref == "ref" and audience == "chat-service" and scopes == ["chat:context:read"]
        return SimpleNamespace(token=Secret("grant-secret"))


@pytest.mark.anyio
@pytest.mark.parametrize("mode,status", [("PUBLIC_RAG", 200), ("DELEGATED", 200),
                                         ("DELEGATED", 403)])
async def test_context_grant_and_revocation(mode, status, caplog):
    run = SimpleNamespace(id=uuid4(), source_message_id=uuid4(), authorization_mode=mode,
                          deadline_at=datetime.now(UTC) + timedelta(seconds=30))

    def handler(request):
        assert request.headers.get("X-AI-Execution-Grant") == (
            "grant-secret" if mode == "DELEGATED" else None)
        assert request.headers["Authorization"] == "Bearer service-token"
        assert request.content == json.dumps({"runId": str(run.id),
            "sourceMessageId": str(run.source_message_id), "maxMessages": 20,
            "maxInputTokens": 12000}, separators=(",", ":")).encode()
        return httpx.Response(status, json={"conversationId": "id", "contextRevision": 1,
            "messages": [], "contextRefs": [], "accessVersion": (
                "delegated:123" if mode == "DELEGATED" else "public_rag:checked")})

    source = ChatContextSource("http://chat", Tokens(), grants=Grants(),
        ref_loader=lambda _: "ref", transport=httpx.MockTransport(handler))
    if status == 403:
        with pytest.raises(PermanentProviderError) as exc:
            await source.messages(run)
        assert exc.value.code == "AI_CONTEXT_REVOKED"
    else:
        context = await source.messages(run)
        assert context.access_version == ("delegated:123" if mode == "DELEGATED"
                                          else "public_rag:checked")
    assert "grant-secret" not in caplog.text
