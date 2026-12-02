"""Optional, budgeted translation of an event brief into an English visual scene."""

import asyncio
import json
import logging
import re
from contextvars import copy_context
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from functools import partial

from pydantic import BaseModel, ConfigDict, Field

from app.copilot.text_generation import _assert_no_contact_data, _schema_text, _unique_object
from app.orchestration.executor import choose_provider, estimate_input_tokens, model_for
from app.providers.base import GenerationBudget, ModelConfig
from app.providers.errors import OutputInvalidError, ProviderError
from app.providers.factory import get_inference_provider
from app.usage.pricing import BudgetUnavailable

log = logging.getLogger(__name__)
SCENE_SECONDS = 20
SCENE_TOKENS = 400


class BannerDirection(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)
    style: str = Field(min_length=1, max_length=200)
    scene: str = Field(min_length=1, max_length=600)


class BannerDirections(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)
    headline: str | None = Field(default=None, max_length=80)
    subline: str | None = Field(default=None, max_length=100)
    directions: list[BannerDirection] = Field(min_length=4, max_length=4)


_NUMBER = re.compile(r"\d+")


def _grounded(text: str | None, brief: str) -> str | None:
    """Keep lettering only when every number in it (dates, years) appears in the brief."""
    if not text:
        return None
    known = {int(value) for value in _NUMBER.findall(brief)}
    return text if all(int(value) in known for value in _NUMBER.findall(text)) else None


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
    amount = conservative.cost(
        input_tokens=estimate_input_tokens(messages) + len(_schema_text(schema).encode("utf-8")),
        output_tokens=SCENE_TOKENS, reasoning_tokens=SCENE_TOKENS,
    )
    result = execution.call_scene_text(price, amount, partial(
        provider.generate, messages, None, schema, deadline, GenerationBudget(SCENE_TOKENS), model,
    ), deadline=deadline)
    if (result.finish_reason != "stop" or result.tool_calls or not result.text
            or (result.usage.output_tokens or 0) > SCENE_TOKENS):
        raise ValueError("invalid scene response")
    data = BannerDirections.model_validate(json.loads(result.text, object_pairs_hook=_unique_object))
    headline = _grounded(data.headline, brief)
    return {
        "headline": headline,
        "subline": _grounded(data.subline, brief) if headline else None,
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
        elif isinstance(exc, OutputInvalidError | ValueError):
            reason = "invalid_output"
        elif isinstance(exc, ProviderError):
            reason = {"AI_INPUT_INVALID": "contact_data", "AI_TIMEOUT": "timeout"}.get(
                exc.code, "provider_error",
            )
        else:
            reason = "unavailable"
        log.info("Banner scene fallback reason=%s", reason)
        return None
