"""Provider selection and accounting for a single banner generation."""

import asyncio
from datetime import UTC, datetime
from decimal import Decimal
from uuid import uuid4

from app.api.schemas_copilot import GENERATION_PATH, utc_timestamp
from app.copilot.banner_scene import write_banner_scene
from app.copilot.schemas import BannerArtifact
from app.orchestration.executor import estimate_input_tokens
from app.providers.errors import ProviderError
from app.providers.images import selection
from app.providers.images.base import (
    ImageInvalidResponse,
    ImageModelConfig,
    ImageQuotaExhausted,
    ImageSafetyBlocked,
    ImageTransientError,
)
from app.providers.images.prompt import build_image_prompt
from app.usage.images import IMAGES_PER_GENERATION, commit_neurons, set_exhausted
from app.usage.pricing import BudgetUnavailable


def record_neurons(connection, hold, count):
    # Decision 31: move the known spend to used and leave any remainder counted.
    spent = hold.amount * count / IMAGES_PER_GENERATION
    if spent:
        updated = connection.execute(
            """
            UPDATE ai_image_neuron_usage
            SET used = LEAST(%s, used + %s), reserved = reserved - %s, version = version + 1
            WHERE day = %s AND reserved >= %s
            """,
            (hold.cap, spent, spent, hold.day, spent),
        )
        if updated.rowcount != 1:
            raise ValueError("neuron hold is missing")


def exhaust_neurons(connection, hold):
    set_exhausted(connection, hold.day, cap=hold.cap)
    commit_neurons(connection, hold, IMAGES_PER_GENERATION)


def image_usage(name, price, reports):
    if name == "cloudflare":
        return Decimal(0), {}
    tokens = {
        "input_tokens": sum(report.input_tokens or 0 for report in reports),
        "output_tokens": sum(report.output_text_tokens or 0 for report in reports),
    }
    if len(reports) != IMAGES_PER_GENERATION or any(
        None in (report.images, report.input_tokens, report.output_text_tokens)
        for report in reports
    ):
        return None, tokens
    return price.image_cost(sum(report.images for report in reports)) + price.cost(**tokens), tokens


async def generate_banner(execution, request, client, *, registry=None):
    settings = execution.settings
    scene = await write_banner_scene(execution, request.brief, registry) or {}
    directions = scene.get("directions")
    if not directions:
        directions = [
            {"style": style, "scene": scene} for style, scene in (
                ("3D illustration", "layered sculptural forms with soft dimensional lighting"),
                ("abstract graphic", "bold geometric shapes and flowing color fields"),
                ("editorial image", "a carefully composed visual still life related to the event"),
                ("minimal", "a restrained composition with generous clean space and one focal form"),
            )
        ]
    def build(**lettering):
        return [build_image_prompt(
            request.brief, mood=request.constraints.tone,
            event_format=request.constraints.eventFormat, locale=request.locale,
            scene=f"{item['style']}: {item['scene']}", **lettering,
        ) for item in directions]

    # Cloudflare's model garbles lettering, so only the OpenAI prompts carry the title.
    prompts = {
        "openai": build(headline=scene.get("headline"), subline=scene.get("subline")),
        "cloudflare": build(),
    }
    input_tokens = sum(estimate_input_tokens([{"content": prompt}]) for prompt in prompts["openai"])

    async def attempt(name, model, invoke):
        execution.check_time()
        if execution.pricing is None:
            raise BudgetUnavailable()
        price = execution.pricing.resolve(name, model, datetime.now(UTC), conservative=True)
        amount = price.image_cost(IMAGES_PER_GENERATION)
        if name == "openai":
            amount += price.cost(input_tokens=input_tokens)
        elif not price.neurons_per_image or amount != 0:
            raise BudgetUnavailable()

        while True:
            reservation, hold = await asyncio.to_thread(
                execution.begin, amount, neurons=price.neurons_per_image
                if name == "cloudflare" else None,
            )
            try:
                result = await invoke(ImageModelConfig(model, price.neurons_per_image))
            except ProviderError as exc:
                reports = getattr(exc, "usage_units", ())
                await asyncio.to_thread(
                    execution.settle, reservation, price, *image_usage(name, price, reports),
                    exhausted=hold if isinstance(exc, ImageQuotaExhausted) else None,
                )
                if name != "cloudflare" or not isinstance(exc, ImageTransientError):
                    raise
                await asyncio.sleep(execution.retry_delay(exc))
            else:
                await asyncio.to_thread(
                    execution.settle, reservation, price,
                    *image_usage(name, price, result.usage_units),
                )
                if result.provider != name:
                    raise ImageInvalidResponse()
                return result, hold

    # Selection expects the provider result; retain only the hold for the chosen batch.
    final_hold = None

    async def run_attempt(name, model, invoke):
        nonlocal final_hold
        result, final_hold = await attempt(name, model, invoke)
        return result

    result = await selection.generate_images(
        settings, client, prompts, IMAGES_PER_GENERATION, execution.deadline,
        run_attempt=run_attempt,
    )
    if not result.images:
        raise ImageSafetyBlocked()
    generation_id = execution.job["id"]
    images = [(uuid4(), image) for image in result.images]
    artifact = BannerArtifact.model_validate({
        "aiGenerated": True,
        "provider": result.provider,
        "images": [
            {
                "imageId": image_id,
                "url": f"{GENERATION_PATH}/{generation_id}/images/{image_id}",
                "expiresAt": utc_timestamp(execution.job["expires_at"]),
                "width": image.width,
                "height": image.height,
                "mimeType": image.mime_type,
            }
            for image_id, image in images
        ],
    }).model_dump(mode="json")
    return {
        "artifact": artifact,
        "missingFields": [],
        "suggestions": [],
        "assumptions": [],
        "warnings": ([{"code": "SAFETY_FILTERED"}]
                     if len(images) < IMAGES_PER_GENERATION else []),
    }, images, final_hold
