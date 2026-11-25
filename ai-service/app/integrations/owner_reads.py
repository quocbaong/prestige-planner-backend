"""Bounded, strictly validated owner AI reads."""
import asyncio
import json
from datetime import date, datetime
from typing import Annotated, Literal
from urllib.parse import quote

import httpx
from pydantic import BaseModel, ConfigDict, Field, model_validator

from app.security.service_token_client import ServiceTokenClient


class OwnerAuthRejected(Exception):
    pass


class OwnerNotFound(Exception):
    pass


class OwnerUnavailable(Exception):
    pass


NonEmpty = Annotated[str, Field(min_length=1)]


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Ticket(StrictModel):
    id: NonEmpty
    eventId: NonEmpty
    registrationId: NonEmpty
    ticketTypeName: NonEmpty
    status: NonEmpty
    checkedInAt: datetime | None
    transferredAt: datetime | None = None
    recipientName: Annotated[str, Field(max_length=255)] | None = None
    recipientEmailMasked: Annotated[str, Field(pattern=r"^[^@\s]\*\*\*@[^@\s]+$")] | None = None

    @model_validator(mode="after")
    def transfer_fields(self):
        fields = {"transferredAt", "recipientName", "recipientEmailMasked"}
        present = fields & self.model_fields_set
        if present and (present != fields or any(getattr(self, f) is None for f in fields)):
            raise ValueError("Invalid transfer")
        return self


class Order(StrictModel):
    id: NonEmpty
    orderNumber: NonEmpty
    eventId: NonEmpty
    eventTitle: NonEmpty
    status: NonEmpty
    createdAt: datetime
    confirmedAt: datetime | None
    cancelledAt: datetime | None
    finalAmount: Annotated[str, Field(pattern=r"^-?[0-9]+(\.[0-9]+)?$")]
    currency: Literal["VND"]
    quantity: Annotated[int, Field(ge=0)]
    tickets: list[Ticket]


class Schedule(StrictModel):
    title: NonEmpty
    startAt: datetime
    endAt: datetime


class Event(StrictModel):
    id: NonEmpty
    title: NonEmpty
    category: NonEmpty
    description: str
    schedule: list[Schedule]
    city: NonEmpty
    venue: NonEmpty
    startAt: datetime
    endAt: datetime
    timezone: NonEmpty
    status: NonEmpty


class OrderPage(StrictModel):
    items: Annotated[list[Order], Field(max_length=10)]
    hasMore: bool
    nextCursor: str | None
    asOf: datetime


class TicketPage(StrictModel):
    items: Annotated[list[Ticket], Field(max_length=10)]
    hasMore: bool
    nextCursor: str | None
    asOf: datetime


class EventPage(StrictModel):
    items: Annotated[list[Event], Field(max_length=10)]
    hasMore: bool
    nextCursor: str | None
    asOf: datetime


class Search(StrictModel):
    cursor: str | None = None
    limit: Annotated[int, Field(ge=1, le=10)] = 10


class OrderSearch(Search):
    timeframe: Literal["UPCOMING", "PAST", "ALL"] = "UPCOMING"


class TicketSearch(Search):
    registrationId: NonEmpty | None = None
    eventId: NonEmpty | None = None


class EventSearch(Search):
    query: Annotated[str, Field(max_length=100)] | None = None
    city: str | None = None
    category: str | None = None
    fromDate: date | None = None


class OwnerReadClient:
    def __init__(self, settings, tokens=None, transport=None):
        self.settings = settings
        self.tokens = tokens or ServiceTokenClient(settings)
        self.transport = transport

    async def check_ownership(self, owner, subject_id, ids):
        async def call():
            if owner not in ("order", "ticket") or not subject_id or not 1 <= len(ids) <= 50:
                raise ValueError
            url = getattr(self.settings, f"{owner}_internal_url")
            if not url:
                raise ValueError
            audience = getattr(self.settings, f"{owner}_service_audience")
            token = await self.tokens.get_token(audience, f"{owner}:ai-ownership")
            async with httpx.AsyncClient(transport=self.transport, timeout=3) as client:
                response = await client.post(
                    url.rstrip("/") + f"/api/v1/internal/ai-read/{owner}s/ownership-checks",
                    headers={"Authorization": f"Bearer {token}"},
                    json={"subjectId": str(subject_id), "ids": ids},
                )
                response.raise_for_status()
                data = response.json()
            if not isinstance(data, dict) or set(data) != {"results"}:
                raise ValueError
            results = data["results"]
            if not isinstance(results, list) or len(results) != len(ids):
                raise ValueError
            checked = {}
            for item in results:
                if (not isinstance(item, dict) or set(item) != {"id", "owned"}
                        or not isinstance(item["id"], str) or type(item["owned"]) is not bool
                        or item["id"] not in ids or item["id"] in checked):
                    raise ValueError
                checked[item["id"]] = item["owned"]
            return checked

        try:
            return await asyncio.wait_for(call(), timeout=3)
        except Exception:
            raise OwnerUnavailable("Owner unavailable") from None

    async def _read(self, owner, path, grant, model, body=None):
        try:
            url = getattr(self.settings, f"{owner}_internal_url")
            if not url:
                raise ValueError
            audience = getattr(self.settings, f"{owner}_service_audience")
            token = await self.tokens.get_token(audience, f"{owner}:ai-read")
            async with httpx.AsyncClient(
                transport=self.transport, timeout=min(self.settings.ai_tool_timeout_seconds, 3)
            ) as client:
                async with client.stream(
                    "POST", url.rstrip("/") + "/api/v1/internal/ai-read/" + path,
                    headers={"Authorization": f"Bearer {token}",
                             "X-AI-Execution-Grant": grant.token.reveal()}, json=body,
                ) as response:
                    if response.status_code == 401:
                        raise OwnerAuthRejected("Owner authentication rejected")
                    if response.status_code in (403, 404):
                        raise OwnerNotFound("Resource unavailable")
                    if response.status_code != 200:
                        raise ValueError
                    data = bytearray()
                    cap = min(self.settings.ai_tool_output_max_bytes, 16384)
                    async for chunk in response.aiter_bytes():
                        if len(data) + len(chunk) > cap:
                            raise ValueError
                        data.extend(chunk)
            return model.model_validate_json(bytes(data))
        except (OwnerAuthRejected, OwnerNotFound):
            raise
        except Exception:
            raise OwnerUnavailable("Owner unavailable") from None

    async def _search(self, owner, grant, request, schema, result):
        try:
            body = schema.model_validate_json(json.dumps(request)).model_dump(
                mode="json", exclude_none=True
            )
        except Exception:
            raise OwnerUnavailable("Owner unavailable") from None
        return await self._read(owner, owner + "s/search", grant, result, body)

    async def search_orders(self, grant, request):
        return await self._search("order", grant, request, OrderSearch, OrderPage)

    async def search_tickets(self, grant, request):
        return await self._search("ticket", grant, request, TicketSearch, TicketPage)

    async def search_events(self, grant, request):
        return await self._search("event", grant, request, EventSearch, EventPage)

    async def get_order(self, grant, resource_id):
        return await self._read("order", "orders/" + quote(str(resource_id), safe=""), grant, Order)

    async def get_ticket(self, grant, resource_id):
        return await self._read(
            "ticket", "tickets/" + quote(str(resource_id), safe=""), grant, Ticket
        )

    async def get_event(self, grant, resource_id):
        return await self._read("event", "events/" + quote(str(resource_id), safe=""), grant, Event)
