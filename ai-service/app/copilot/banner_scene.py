"""Optional, budgeted translation of an event brief into an English visual scene."""

import asyncio
import json
import logging
import re
from contextvars import copy_context
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from functools import partial
from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, ValidationError

from app.copilot.text_generation import _assert_no_contact_data, _schema_text, _unique_object
from app.orchestration.executor import choose_provider, estimate_input_tokens, model_for
from app.providers.base import GenerationBudget, ModelConfig
from app.providers.errors import OutputInvalidError, ProviderError
from app.providers.factory import get_inference_provider
from app.usage.pricing import BudgetUnavailable

log = logging.getLogger(__name__)
SCENE_SECONDS = 20
# Four directions plus the poster text fields.
SCENE_TOKENS = 1800


class BannerDirection(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)
    style: str = Field(min_length=1, max_length=200)
    scene: str = Field(min_length=1, max_length=600)


class BannerPoster(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)
    label: str | None = Field(default=None, max_length=40)
    headline: str = Field(min_length=1, max_length=80)
    subtitle: str | None = Field(default=None, max_length=100)
    audience: str | None = Field(default=None, max_length=120)
    date: str | None = Field(default=None, max_length=60)
    time: str | None = Field(default=None, max_length=40)
    venue: str | None = Field(default=None, max_length=100)
    address: str | None = Field(default=None, max_length=120)
    highlights: list[Annotated[str, Field(min_length=1, max_length=40)]] = Field(
        default_factory=list, max_length=4,
    )


class BannerDirections(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    poster: BannerPoster | None = None
    directions: list[BannerDirection] = Field(min_length=4, max_length=4)


_NUMBER = re.compile(r"\d+")


def _grounded_poster(poster: BannerPoster | None, brief: str) -> dict | None:
    """Drop any line whose numbers (dates, times, years) do not appear in the brief."""
    if poster is None:
        return None
    known = {int(value) for value in _NUMBER.findall(brief)}

    def grounded(text):
        return bool(text) and all(int(value) in known for value in _NUMBER.findall(text))

    if not grounded(poster.headline):
        return None
    fields = {
        key: value for key, value in poster.model_dump(exclude={"highlights"}).items()
        if grounded(value)
    }
    return {**fields, "highlights": [item for item in poster.highlights if grounded(item)]}


class _InvalidScene(ValueError):
    """Only a fixed reason code may reach the retry message and logs."""


def _parse_scene(result):
    tokens = result.usage.output_tokens or 0
    if result.finish_reason == "length" or tokens > SCENE_TOKENS:
        raise _InvalidScene("token_limit")
    if result.finish_reason != "stop" or result.tool_calls or not result.text:
        raise _InvalidScene("invalid_output")
    try:
        body = json.loads(result.text, object_pairs_hook=_unique_object)
    except (ValueError, RecursionError):
        raise _InvalidScene("token_limit" if tokens >= SCENE_TOKENS else "invalid_json") from None
    try:
        data = BannerDirections.model_validate(body)
    except ValidationError:
        raise _InvalidScene("invalid_schema") from None
    if len({" ".join(item.scene.casefold().split()) for item in data.directions}) != 4:
        raise _InvalidScene("duplicate_scenes")
    return data


def _write_scene(execution, brief, registry, deadline):
    execution.check_time()
    _assert_no_contact_data(brief)
    if execution.pricing is None or execution.settings.ai_daily_cost_limit is None:
        raise BudgetUnavailable()
    _, prompt = registry.pin_for_run("copilot.BANNER")
    schema = BannerDirections.model_json_schema()
    messages = [
        {"role": "system", "content": prompt + "\n" + _schema_text(schema)},
        {"role": "user", "content": _schema_text({"untrusted_data": {"brief": brief}})},
    ]
    settings = replace(execution.settings, ai_provider_timeout_seconds=min(
        execution.settings.ai_provider_timeout_seconds, SCENE_SECONDS,
    ))
    name = choose_provider(settings)
    model = ModelConfig(model_for(settings, name), thinking=False)
    provider = get_inference_provider(settings)
    now = datetime.now(UTC)
    price = execution.pricing.resolve(name, model.model, now)
    conservative = execution.pricing.resolve(name, model.model, now, conservative=True)
    schema_bytes = len(_schema_text(schema).encode("utf-8"))
    for attempt in range(2):
        execution.check_time()
        if datetime.now(UTC) >= deadline:
            raise TimeoutError()
        amount = conservative.cost(
            input_tokens=estimate_input_tokens(messages) + schema_bytes,
            output_tokens=SCENE_TOKENS, reasoning_tokens=SCENE_TOKENS,
        )
        try:
            result = execution.call_scene_text(price, amount, partial(
                provider.generate, messages, None, schema, deadline,
                GenerationBudget(SCENE_TOKENS), model,
            ), deadline=deadline)
            data = _parse_scene(result)
            break
        except (_InvalidScene, OutputInvalidError) as exc:
            reason = str(exc) if isinstance(exc, _InvalidScene) else exc.reason
            if attempt or not execution.settings.ai_max_schema_repairs or reason == "filtered":
                raise
            log.info("Banner scene repair reason=%s", reason)
            messages = [*messages, {"role": "user", "content": (
                f"Replace the invalid output ({reason}). Return compact JSON matching the schema. "
                "Write exactly four different subjects and compositions, under 30 words each. "
                "Keep poster fields short and omit optional details if necessary."
            )}]
    return {
        "poster": _grounded_poster(data.poster, brief),
        "directions": [{"style": item.style, "scene": item.scene} for item in data.directions],
    }


async def write_banner_scene(execution, brief, registry):
    """Bound the optional step; a late synchronous response still settles its own usage."""
    try:
        execution.check_time()
        deadline = min(execution.deadline, datetime.now(UTC) + timedelta(seconds=SCENE_SECONDS))
        timeout = max(0, (deadline - datetime.now(UTC)).total_seconds())
        work = partial(_write_scene, execution, brief, registry, deadline)
        async with asyncio.timeout(timeout):
            scene = await asyncio.get_running_loop().run_in_executor(
                execution.text_executor, copy_context().run, work,
            )
        execution.check_time()
        return scene
    except Exception as exc:
        # Never log exception messages: providers and validation errors can contain the brief.
        if isinstance(exc, TimeoutError):
            reason = "timeout"
        elif isinstance(exc, BudgetUnavailable):
            reason = "budget_unavailable"
        elif isinstance(exc, _InvalidScene):
            reason = str(exc)
        elif isinstance(exc, OutputInvalidError):
            reason = exc.reason
        elif isinstance(exc, ValueError):
            reason = "invalid_output"
        elif isinstance(exc, ProviderError):
            reason = {"AI_INPUT_INVALID": "contact_data", "AI_TIMEOUT": "timeout"}.get(
                exc.code, "provider_error",
            )
        else:
            reason = "unavailable"
        log.info("Banner scene fallback reason=%s", reason)
        return None
