"""Fetch run-bound, untrusted conversation data from Chat over the service channel."""
import asyncio
from dataclasses import dataclass
from datetime import UTC, datetime

import httpx
from fastapi import HTTPException

from app.integrations.auth_grants import AuthorizationRevoked, AuthorizationUnavailable, GrantClient
from app.persistence.db import create_pool
from app.persistence.repositories import runs
from app.providers.errors import PermanentProviderError, TransientProviderError


@dataclass(frozen=True)
class ChatContext:
    messages: list[dict[str, str]]
    context_refs: list
    access_version: str | int


class ChatContextSource:
    def __init__(self, base_url, tokens, *, transport=None, grants=None, ref_loader=None):
        self.base_url = base_url.rstrip("/")
        self.tokens = tokens
        self.transport = transport
        self.grants = grants
        self.ref_loader = ref_loader

    def _authorization_ref(self, run_id):
        pool = create_pool(self.tokens._settings)
        try:
            pool.open(wait=True)
            return runs.authorization_ref(pool, run_id)
        finally:
            pool.close()

    async def messages(self, run):
        timeout = min(3.0, (run.deadline_at - datetime.now(UTC)).total_seconds())
        if timeout <= 0:
            raise TransientProviderError("AI_PROVIDER_UNAVAILABLE")
        try:
            async with asyncio.timeout(timeout):
                token = await self.tokens.get_token(
                    audience="chat-service", scope="ai:context:read")
                headers = {"Authorization": "Bearer " + token}
                if getattr(run, "authorization_mode", "PUBLIC_RAG") == "DELEGATED":
                    loader = self.ref_loader or self._authorization_ref
                    try:
                        ref = await asyncio.to_thread(loader, run.id)
                    except Exception:
                        raise TransientProviderError("AI_PROVIDER_UNAVAILABLE") from None
                    grants = self.grants or GrantClient(self.tokens._settings, self.tokens)
                    grant = await grants.issue(ref, run.id, "chat-service",
                                               ["chat:context:read"], run.deadline_at)
                    headers["X-AI-Execution-Grant"] = grant.token.reveal()
                async with httpx.AsyncClient(transport=self.transport, timeout=timeout) as client:
                    response = await client.post(
                        self.base_url + "/internal/v1/ai-context",
                        headers=headers,
                        json={"runId": str(run.id), "sourceMessageId": str(run.source_message_id),
                              "maxMessages": 20, "maxInputTokens": 12000},
                    )
            if response.status_code in (401, 403, 404, 409):
                raise PermanentProviderError("AI_CONTEXT_REVOKED")
            if response.status_code >= 500:
                raise TransientProviderError("AI_PROVIDER_UNAVAILABLE")
            if response.status_code != 200:
                raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
            result = self._parse(response.json())
            if getattr(run, "authorization_mode", "PUBLIC_RAG") == "DELEGATED":
                version = result.access_version
                if (not isinstance(version, str) or not version.startswith("delegated:")
                        or not version.removeprefix("delegated:").isascii()
                        or not version.removeprefix("delegated:").isdigit()):
                    raise ValueError("Invalid context")
            return result
        except AuthorizationRevoked:
            raise PermanentProviderError("AI_CONTEXT_REVOKED") from None
        except AuthorizationUnavailable:
            raise TransientProviderError("AI_PROVIDER_UNAVAILABLE") from None
        except (TimeoutError, httpx.RequestError, HTTPException):
            raise TransientProviderError("AI_PROVIDER_UNAVAILABLE") from None
        except (ValueError, TypeError, KeyError):
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE") from None

    @staticmethod
    def _parse(data):
        if not isinstance(data, dict) or set(data) != {
            "conversationId", "contextRevision", "messages", "contextRefs", "accessVersion"
        }:
            raise ValueError("Invalid context")
        if (not isinstance(data["conversationId"], str) or not data["conversationId"]
                or not isinstance(data["contextRefs"], list)
                or not isinstance(data["messages"], list) or len(data["messages"]) > 20):
            raise ValueError("Invalid context")
        for field in ("contextRevision", "accessVersion"):
            value = data[field]
            if isinstance(value, bool) or not isinstance(value, str | int) or value == "":
                raise ValueError("Invalid context")
        result = []
        for message in data["messages"]:
            if (not isinstance(message, dict) or set(message) != {"id", "role", "body"}
                    or not isinstance(message["id"], str) or not message["id"]
                    or message["role"] not in ("user", "assistant")
                    or not isinstance(message["body"], str)):
                raise ValueError("Invalid context")
            result.append({"role": message["role"], "content": message["body"]})
        return ChatContext(result, data["contextRefs"], data["accessVersion"])
