"""Strict wire models for Chat's internal run API."""

from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, StrictInt, field_validator, model_validator


class StrictBody(BaseModel):
    model_config = ConfigDict(extra="forbid")


class ContextRef(StrictBody):
    type: Literal["EVENT"]
    eventId: str = Field(min_length=1, pattern=r"\S")


class Dispatch(StrictBody):
    schemaVersion: Literal[1]
    runId: UUID
    turnId: UUID
    attempt: StrictInt = Field(ge=1)
    conversationId: UUID
    sourceMessageId: UUID
    requesterRef: str = Field(min_length=1)
    organizationRef: str | None = Field(default=None, min_length=1)
    feature: str = Field(min_length=1)
    contextRefs: list[ContextRef] = Field(max_length=1)
    authorizationMode: Literal["PUBLIC_RAG", "DELEGATED"]
    authorizationRef: str | None
    deadlineAt: datetime
    promptConfigRef: str = Field(min_length=1)
    correlationId: str = Field(min_length=1)
    causationId: str = Field(min_length=1)

    @field_validator("schemaVersion", mode="before")
    @classmethod
    def validate_version(cls, value):
        if type(value) is not int:
            raise ValueError("Invalid schema version")
        return value

    @model_validator(mode="after")
    def validate_authorization(self):
        if (self.authorizationMode == "PUBLIC_RAG" and self.authorizationRef is not None) or (
            self.authorizationMode == "DELEGATED" and not self.authorizationRef
        ) or self.deadlineAt.utcoffset() is None:
            raise ValueError("Invalid authorization or deadline")
        if "organizationRef" in self.model_fields_set and self.organizationRef is None:
            raise ValueError("Invalid organization")
        return self


class CancelRequest(StrictBody):
    expectedVersion: StrictInt = Field(ge=1)
    reason: str = Field(min_length=1)


class AckRequest(StrictBody):
    resultEventId: UUID
    messageId: str | None = None
    deliveryStatus: Literal["COMMITTED", "SUPPRESSED"]
