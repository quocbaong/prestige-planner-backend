"""Organizer generation wire schemas and structured artifact output."""

import re
from datetime import datetime
from functools import cache
from typing import Annotated, Literal
from uuid import UUID
from zoneinfo import available_timezones

from pydantic import (
    AfterValidator,
    BaseModel,
    BeforeValidator,
    ConfigDict,
    Field,
    TypeAdapter,
    WithJsonSchema,
    field_validator,
    model_validator,
)

UTC_TIMESTAMP = r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z$"
TITLE_LIMIT = 300
SHORT_DESCRIPTION_LIMIT = 500


def parse_timestamp(value: str) -> datetime:
    if not isinstance(value, str) or not re.fullmatch(UTC_TIMESTAMP, value):
        raise ValueError("Expected an RFC3339 UTC timestamp")
    return datetime.fromisoformat(value)


@cache
def _iana_timezones() -> frozenset[str]:
    return frozenset(available_timezones())


def valid_timezone(value: str) -> str:
    if value not in _iana_timezones():
        raise ValueError("Expected an IANA timezone")
    return value


def nonblank(value: str) -> str:
    if not value.strip():
        raise ValueError("Expected nonblank text")
    return value


Timestamp = Annotated[
    datetime,
    BeforeValidator(parse_timestamp),
    WithJsonSchema({"type": "string", "format": "date-time", "pattern": UTC_TIMESTAMP}),
]
Nonblank = Annotated[str, Field(min_length=1), AfterValidator(nonblank)]
Venue = Annotated[Nonblank, Field(max_length=300)]
City = Annotated[Nonblank, Field(max_length=100)]
Timezone = Annotated[Nonblank, Field(max_length=64), AfterValidator(valid_timezone)]
MaxItems = Annotated[int, Field(ge=1, le=30)]
PositiveInt = Annotated[int, Field(gt=0)]


class ClosedModel(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, hide_input_in_errors=True)


class RequestModel(ClosedModel):
    @model_validator(mode="after")
    def reject_explicit_null(self):
        if any(getattr(self, name) is None for name in self.model_fields_set):
            raise ValueError("Omit optional input fields when unused")
        return self


class ExistingContentConstraints(RequestModel):
    existingContent: Nonblank | None = None


class CopyConstraints(ExistingContentConstraints):
    audience: Nonblank | None = None
    tone: Nonblank | None = None


class DescriptionConstraints(CopyConstraints):
    eventFormat: Nonblank | None = None


class EventWindowConstraints(ExistingContentConstraints):
    startDate: Timestamp | None = None
    endDate: Timestamp | None = None

    @model_validator(mode="after")
    def validate_window(self):
        if self.startDate is not None and self.endDate is not None:
            if self.endDate <= self.startDate:
                raise ValueError("endDate must be after startDate")
        return self


class EventDraftConstraints(DescriptionConstraints, EventWindowConstraints):
    maxAttendees: PositiveInt | None = None
    venue: Venue | None = None
    address: Nonblank | None = None
    city: City | None = None


class TimelineConstraints(EventWindowConstraints):
    maxItems: MaxItems | None = None


class ScheduleConstraints(TimelineConstraints):
    eventFormat: Nonblank | None = None


class ChecklistConstraints(ExistingContentConstraints):
    startDate: Timestamp | None = None
    eventFormat: Nonblank | None = None
    maxAttendees: PositiveInt | None = None
    maxItems: MaxItems | None = None


class BannerConstraints(DescriptionConstraints):
    city: City | None = None


class GenerationInput(RequestModel):
    brief: Annotated[Nonblank, Field(max_length=8000)]
    locale: Literal["vi-VN", "en-US"]
    timezone: Timezone
    eventId: Nonblank | None = None
    formRevision: Annotated[int, Field(ge=0)] | None = None


class EventDraftRequest(GenerationInput):
    type: Literal["EVENT_DRAFT"]
    constraints: EventDraftConstraints = Field(default_factory=EventDraftConstraints)


class DescriptionRequest(GenerationInput):
    type: Literal["DESCRIPTION"]
    constraints: DescriptionConstraints = Field(default_factory=DescriptionConstraints)


class ScheduleRequest(GenerationInput):
    type: Literal["SCHEDULE"]
    constraints: ScheduleConstraints = Field(default_factory=ScheduleConstraints)


class TimelineRequest(GenerationInput):
    type: Literal["TIMELINE"]
    constraints: TimelineConstraints = Field(default_factory=TimelineConstraints)


class ChecklistRequest(GenerationInput):
    type: Literal["CHECKLIST"]
    constraints: ChecklistConstraints = Field(default_factory=ChecklistConstraints)


class BannerRequest(GenerationInput):
    backgroundId: Annotated[UUID, Field(strict=False)] | None = None
    improveFrom: Annotated[UUID, Field(strict=False)] | None = None
    type: Literal["BANNER"]
    constraints: BannerConstraints = Field(default_factory=BannerConstraints)


class MarketingRequest(GenerationInput):
    type: Literal["MARKETING_EMAIL", "MARKETING_SOCIAL", "ANNOUNCEMENT"]
    constraints: CopyConstraints = Field(default_factory=CopyConstraints)


GenerationRequest = Annotated[
    EventDraftRequest | DescriptionRequest | ScheduleRequest | TimelineRequest
    | ChecklistRequest | BannerRequest | MarketingRequest,
    Field(discriminator="type"),
]
GENERATION_REQUEST = TypeAdapter(GenerationRequest)


class DescriptionArtifact(ClosedModel):
    description: Nonblank
    shortDesc: Annotated[Nonblank, Field(max_length=SHORT_DESCRIPTION_LIMIT)]


class TicketDraft(ClosedModel):
    name: Nonblank
    price: Annotated[int, Field(ge=0)] | None = None
    totalQuantity: PositiveInt | None = None
    maxPerOrder: PositiveInt | None = None


class EventDraftArtifact(DescriptionArtifact):
    ticketTypes: list[TicketDraft] = Field(default_factory=list)
    title: Annotated[Nonblank, Field(max_length=TITLE_LIMIT)]
    category: Nonblank | None = None
    eventFormat: Literal["OFFLINE", "ONLINE"] | None = None
    tags: list[Nonblank]
    venue: Venue | None = None
    address: Nonblank | None = None
    city: City | None = None
    startDate: Timestamp | None = None
    endDate: Timestamp | None = None
    registrationDeadline: Timestamp | None = None
    timezone: Timezone


class ArtifactItem(ClosedModel):
    clientItemId: Nonblank
    title: Annotated[Nonblank, Field(max_length=TITLE_LIMIT)]


class ScheduleItem(ArtifactItem):
    description: str | None = None
    speaker: str | None = None
    location: str | None = None
    startClock: Annotated[str, Field(pattern=r"^([01]\d|2[0-3]):[0-5]\d$")]
    endClock: Annotated[str, Field(pattern=r"^([01]\d|2[0-3]):[0-5]\d$")]

    @field_validator("endClock", mode="before")
    @classmethod
    def normalize_midnight(cls, value):
        return "00:00" if value == "24:00" else value

    # Which event day the clocks belong to: 0 is the first day. Bounded by the 30-item cap.
    dayOffset: Annotated[int, Field(ge=0, le=29, strict=True)] = 0
    startTime: Timestamp | None = None
    endTime: Timestamp | None = None
    sortOrder: int


class ScheduleArtifact(ClosedModel):
    items: Annotated[list[ScheduleItem], Field(max_length=30)]


class TimelineItem(ArtifactItem):
    description: str | None = None
    startTime: Timestamp
    endTime: Timestamp | None = None
    resourceRef: Nonblank | None = None


class TimelineArtifact(ClosedModel):
    items: list[TimelineItem]


class ChecklistItem(ArtifactItem):
    dueAt: Timestamp | None = None
    assigneeSuggestion: str | None = None
    category: Nonblank


class ChecklistArtifact(ClosedModel):
    items: list[ChecklistItem]


class BannerImage(ClosedModel):
    suggestion: Annotated[str, Field(min_length=1, max_length=320)] | None = None
    design: Annotated[str, Field(max_length=32)] | None = None
    source: Literal["AI_GENERATED", "USER_BACKGROUND"] | None = None
    imageId: Annotated[UUID, Field(strict=False)]
    url: Annotated[str, Field(pattern=(
        r"^/api/v1/ai/organizer/generations/"
        r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}/images/"
        r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$"
    ))]
    expiresAt: Timestamp
    width: PositiveInt
    height: PositiveInt
    mimeType: Literal["image/png", "image/jpeg"]


class BannerArtifact(ClosedModel):
    reviewStatus: Literal["PENDING", "DONE", "UNAVAILABLE"] | None = None
    reviewSummary: Annotated[str, Field(max_length=500)] | None = None
    images: Annotated[list[BannerImage], Field(min_length=1, max_length=4)]
    aiGenerated: Literal[True]
    provider: Literal["cloudflare", "openai", "pillow"]
    improvedFrom: Annotated[UUID, Field(strict=False)] | None = None


class MarketingEmailArtifact(ClosedModel):
    subject: Nonblank
    preheader: str | None = None
    bodyText: Nonblank


class MarketingSocialArtifact(ClosedModel):
    headline: str | None = None
    bodyText: Nonblank


class AnnouncementArtifact(MarketingSocialArtifact):
    pass


class SafetyFilteredWarning(ClosedModel):
    code: Literal["SAFETY_FILTERED"]


class ScheduleOverlapWarning(ClosedModel):
    code: Literal["SCHEDULE_OVERLAP"]
    clientItemIds: Annotated[list[Nonblank], Field(min_length=2)]

    @field_validator("clientItemIds")
    @classmethod
    def unique_ids(cls, ids: list[str]) -> list[str]:
        if len(set(ids)) != len(ids):
            raise ValueError("Expected distinct item IDs")
        return ids


GenerationWarning = Annotated[
    SafetyFilteredWarning | ScheduleOverlapWarning, Field(discriminator="code")
]


class ArtifactEnvelope[Artifact: ClosedModel](ClosedModel):
    artifact: Artifact
    missingFields: list[Nonblank]
    suggestions: Annotated[list[Nonblank], Field(max_length=5)] = Field(default_factory=list)
    assumptions: list[Nonblank]
    warnings: list[GenerationWarning]


class ModelOutput[Artifact: ClosedModel](ArtifactEnvelope[Artifact]):
    # Warnings are derived by the server. Require the model's envelope field to be empty.
    warnings: Annotated[list[GenerationWarning], Field(max_length=0),
                        WithJsonSchema({"type": "array", "items": {"type": "object"},
                                        "maxItems": 0})]


TEXT_ARTIFACT_MODELS = {
    "EVENT_DRAFT": EventDraftArtifact,
    "DESCRIPTION": DescriptionArtifact,
    "SCHEDULE": ScheduleArtifact,
    "TIMELINE": TimelineArtifact,
    "CHECKLIST": ChecklistArtifact,
    "MARKETING_EMAIL": MarketingEmailArtifact,
    "MARKETING_SOCIAL": MarketingSocialArtifact,
    "ANNOUNCEMENT": AnnouncementArtifact,
}
