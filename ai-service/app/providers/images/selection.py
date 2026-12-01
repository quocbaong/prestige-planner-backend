"""Pick one provider for an entire banner generation."""

from collections.abc import Awaitable, Callable
from datetime import datetime
from functools import partial

import httpx
from app.config import Settings
from app.providers.images.base import (
    ImageModelConfig,
    ImageResult,
    ImageSafetyBlocked,
    ImageTransientError,
    ProviderName,
)
from app.providers.images.cloudflare import CloudflareImageProvider
from app.providers.images.google import GoogleImageProvider
from app.usage.pricing import BudgetUnavailable

RunAttempt = Callable[
    [ProviderName, str, Callable[[ImageModelConfig], Awaitable[ImageResult]]],
    Awaitable[ImageResult],
]


def choose(settings: Settings) -> tuple[ProviderName, ...]:
    return ("google", "cloudflare") if settings.ai_image_google_enabled else ("cloudflare",)


async def generate_images(
    settings: Settings, client: httpx.AsyncClient, prompt: str, count: int, deadline: datetime,
    *, run_attempt: RunAttempt,
) -> ImageResult:
    """The caller's run_attempt reserves the whole batch, then settles its result or error."""
    if settings.ai_daily_cost_limit is None:
        raise BudgetUnavailable("AI_BUDGET_UNAVAILABLE")
    for name in choose(settings):
        timeout = settings.ai_image_request_timeout_seconds
        if name == "google":
            provider = GoogleImageProvider(client, api_key=settings.gemini_api_key, timeout=timeout)
            model = settings.ai_image_google_model
        else:
            provider = CloudflareImageProvider(
                client, account_id=settings.ai_image_cf_account_id,
                api_token=settings.ai_image_cf_api_token, timeout=timeout,
            )
            model = settings.ai_image_cf_model
        generate = partial(
            provider.generate_images,
            prompt, count, settings.ai_image_banner_aspect_ratio, deadline,
        )
        try:
            result = await run_attempt(name, model, generate)
        except (ImageTransientError, BudgetUnavailable):
            if name == "google":
                continue
            raise
        if not result.images:
            error = ImageSafetyBlocked()
            error.usage_units = result.usage_units
            raise error
        return result
    raise AssertionError("AI_PROVIDER_UNAVAILABLE")
