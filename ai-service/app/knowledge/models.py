"""Validation and policy for knowledge documents."""

import hashlib
import re
import unicodedata
from datetime import UTC, datetime

from app.core.errors import AiError


def invalid(field, reason="Invalid value"):
    raise AiError("AI_INPUT_INVALID", 422, "Invalid input", [{"field": field, "reason": reason}])


def forbidden():
    raise AiError("AI_FEATURE_FORBIDDEN", 403, "Operation forbidden")


def normalize(text):
    if not isinstance(text, str):
        invalid("text")
    text = unicodedata.normalize("NFC", text.replace("\r\n", "\n").replace("\r", "\n")).strip()
    if not 1 <= len(text) <= 100000:
        invalid("text")
    return text


def content(title, text, locale, effective_from, effective_to):
    if not isinstance(title, str) or not 1 <= len(title.strip()) <= 255:
        invalid("title")
    if locale not in ("vi-VN", "en-US"):
        invalid("locale")
    text = normalize(text)
    for value in (effective_from, effective_to):
        if value is not None and (not isinstance(value, datetime) or value.utcoffset() is None):
            invalid("effectiveFrom")
    start = effective_from.astimezone(UTC) if effective_from else None
    end = effective_to.astimezone(UTC) if effective_to else None
    if start and end and start >= end:
        invalid("effectiveTo")
    return title.strip(), text, hashlib.sha256(text.encode()).hexdigest(), start, end


def key_valid(key):
    if not isinstance(key, str) or not re.fullmatch(r"[A-Za-z0-9._:-]{1,64}", key):
        invalid("Idempotency-Key")


def review_flags(status, creator, submitter, actor, enabled, reviewer=True):
    own = actor in (creator, submitter)
    eligible = reviewer and status == "PENDING_REVIEW"
    return {
        "canReview": bool(eligible and (not own or enabled)),
        "selfReviewException": bool(eligible and own and enabled),
    }
