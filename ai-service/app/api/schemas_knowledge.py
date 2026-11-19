"""Public knowledge request schemas."""
from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, model_validator


class StrictBody(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Content(StrictBody):
    title: str = Field(min_length=1, max_length=255)
    text: str = Field(min_length=1, max_length=100000)
    locale: Literal["vi-VN", "en-US"]
    effectiveFrom: datetime | None = None
    effectiveTo: datetime | None = None


class Create(Content):
    sourceType: Literal["PLATFORM_FAQ", "EVENT_FAQ", "EVENT_POLICY", "EVENT_CONTENT"]
    scope: Literal["PLATFORM_PUBLIC", "EVENT_PUBLIC", "EVENT_OWNER_ONLY"]
    eventId: UUID | None = None

    @model_validator(mode="after")
    def check_event_scope(self):
        if self.scope == "PLATFORM_PUBLIC":
            if "eventId" in self.model_fields_set:
                raise ValueError("eventId is not allowed")
        elif self.eventId is None:
            raise ValueError("eventId is required")
        return self


class Version(Content):
    expectedVersion: int = Field(ge=1, strict=True)


class Expected(StrictBody):
    expectedVersion: int = Field(ge=1, strict=True)


class Review(Expected):
    decision: Literal["APPROVE", "REJECT"]
    reason: str = Field(min_length=10, max_length=1000)


class Withdraw(Expected):
    reason: str = Field(min_length=1, max_length=1000)


class Reindex(Expected):
    documentVersion: int = Field(ge=1, strict=True)
