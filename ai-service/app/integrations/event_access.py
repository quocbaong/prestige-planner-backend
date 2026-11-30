"""Fail-closed, uncached Event ownership decisions."""
from dataclasses import dataclass
from datetime import datetime
from uuid import UUID

import httpx

from app.core.errors import AiError


@dataclass(frozen=True)
class PublicDecision:
    allowed: bool
    revision: str


class EventAccessClient:
    def __init__(self, settings, tokens, transport=None):
        self.settings = settings
        self.tokens = tokens
        self.transport = transport

    async def manage(self, event_id, actor):
        return (await self._decision(event_id, "KNOWLEDGE_MANAGE", actor)).allowed

    async def copilot_owner(self, event_id, actor):
        return (await self._decision(event_id, "COPILOT_CONTEXT", actor)).allowed

    async def read_public(self, event_id):
        return await self._decision(event_id, "RAG_READ_PUBLIC", None)

    async def _decision(self, event_id, action, actor):
        try:
            requires_actor = action != "RAG_READ_PUBLIC"
            if action == "COPILOT_CONTEXT" and (not isinstance(actor, str) or not actor.strip()):
                raise ValueError
            token = await self.tokens.get_token("event-service", "event:access-decision")
            async with httpx.AsyncClient(
                transport=self.transport, timeout=self.settings.ai_event_access_timeout_seconds
            ) as client:
                request = {"eventId": str(event_id), "action": action}
                if requires_actor:
                    request["actingUserRef"] = actor
                response = await client.post(
                    self.settings.event_internal_url.rstrip("/")
                    + "/api/v1/internal/ai-read/event-access-decisions",
                    headers={"Authorization": f"Bearer {token}"},
                    json=request,
                )
                response.raise_for_status()
                value = response.json()
            fields = {"eventId", "action", "allowed", "reasonCode", "visibility", "ownerRef",
                      "revision", "checkedAt"}
            if (not isinstance(value, dict) or set(value) != fields
                    or UUID(value["eventId"]) != UUID(str(event_id))
                    or value["action"] != action
                    or type(value["allowed"]) is not bool
                    or value["visibility"] not in ("PUBLIC", "NOT_PUBLIC")
                    or not isinstance(value["revision"], str) or not value["revision"]
                    or not isinstance(value["checkedAt"], str)
                    or datetime.fromisoformat(value["checkedAt"].replace("Z", "+00:00")).tzinfo
                    is None):
                raise ValueError
            if value["allowed"]:
                expected_owner = actor if requires_actor else None
                if (value["reasonCode"] is not None or value["ownerRef"] != expected_owner
                        or (action == "RAG_READ_PUBLIC" and value["visibility"] != "PUBLIC")):
                    raise ValueError
            elif value["reasonCode"] not in ("NOT_OWNER", "NOT_AVAILABLE") or (
                value["ownerRef"] is not None
            ):
                raise ValueError
            return PublicDecision(value["allowed"], value["revision"])
        except Exception:
            raise AiError("AI_PROVIDER_UNAVAILABLE", 503, "Event access unavailable") from None
