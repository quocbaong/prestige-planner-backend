"""Provider selection and accounting for a single banner generation."""

import asyncio
from datetime import UTC, datetime
from decimal import Decimal
from uuid import uuid4

from app.api.schemas_copilot import GENERATION_PATH, utc_timestamp
from app.copilot import banner_vision
from app.copilot.banner_composer import PhotoPlan, compose
from app.copilot.banner_scene import write_banner_scene
from app.copilot.schemas import BannerArtifact
from app.copilot.text_generation import _assert_no_contact_data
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
from app.providers.images.prompt import (
    _DEFAULT_SCENE,
    _SCENES,
    build_image_prompt,
    event_category,
    wants_no_text,
)
from app.usage.images import IMAGES_PER_GENERATION, commit_neurons, set_exhausted
from app.usage.pricing import BudgetUnavailable


def record_neurons(connection, hold, count, expected=IMAGES_PER_GENERATION):
    # Decision 31: move the known spend to used and leave any remainder counted.
    spent = hold.amount * count / expected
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


def image_usage(name, price, reports, expected=IMAGES_PER_GENERATION):
    if name == "cloudflare":
        return Decimal(0), {}
    tokens = {
        "input_tokens": sum(report.input_tokens or 0 for report in reports),
        "output_tokens": sum(report.output_text_tokens or 0 for report in reports),
    }
    if len(reports) != expected or any(
        None in (report.images, report.input_tokens, report.output_text_tokens)
        for report in reports
    ):
        return None, tokens
    return price.image_cost(sum(report.images for report in reports)) + price.cost(**tokens), tokens


def _fallback_poster(brief: str, limit=100) -> dict | None:
    """Use only the labeled header from buildBannerBrief, never free-form description text."""
    fields = {}
    for line in brief.strip().splitlines():
        label, sep, value = line.partition(":")
        key = label.strip().casefold()
        if not sep or key in {"mô tả", "description", "yêu cầu hình ảnh", "image requirements"}:
            break
        fields.setdefault(key, value.strip())
    title = fields.get("tên sự kiện") or fields.get("event title") or fields.get("event name")
    if not title or len(title) > limit or title == "Sự kiện":
        return None
    poster = {
        "headline": title,
        "date": fields.get("thời gian") or fields.get("thời gian bắt đầu"),
        "venue": fields.get("địa điểm") or fields.get("thành phố") or fields.get("nền tảng"),
    }
    try:
        _assert_no_contact_data(poster)
    except ProviderError:
        return None
    return poster


def _fallback_directions(brief: str) -> list[dict[str, str]]:
    category = event_category(brief)
    setting = _SCENES.get(category, _DEFAULT_SCENE)
    subjects = {
        "TECH": ("a sculpted neural network of connected glass nodes",
                 "a layered circuit board forming a digital wave",
                 "a technology keynote stage with a panoramic abstract projection",
                 "a close-up of an illuminated processor and optical fibres"),
        "MUSIC": ("a sculpted treble clef", "overlapping vinyl records", setting,
                  "a macro view of vibrating guitar strings"),
        "SPORTS": ("a sculpted trophy", "dynamic silhouettes of sports equipment", setting,
                   "a close-up of a medal on textured fabric"),
        "EDUCATION": ("an open book with folded paper shapes", "a geometric library collage",
                      setting, "a close-up of pencils and a blank sketchbook"),
    }.get(category, (
        f"a single iconic object inspired by {setting}, isolated against deep blue",
        f"an abstract overhead collage of materials and shapes inspired by {setting}",
        f"a wide establishing view of {setting}",
        f"a macro study of textures and details found in {setting}, no wide view",
    ))
    styles = ("3D illustration", "bold graphic cut-paper design in coral and cream",
              "wide-angle editorial photograph", "intimate cinematic still life")
    return [{"style": style, "scene": subject}
            for style, subject in zip(styles, subjects, strict=True)]


async def generate_banner(execution, request, client, *, registry=None):
    settings = execution.settings
    edit = getattr(execution, "banner_edit", None)
    items = edit["images"] if edit else []
    originals = [i for i in items if i.get("source") == "USER_BACKGROUND"]
    ai_items = items[:len(items)-len(originals)]
    indices = ([i for i, item in enumerate(ai_items) if item.get("suggestion")]
               if edit else ([] if request.backgroundId else list(range(IMAGES_PER_GENERATION))))
    slots = ([i for i, item in enumerate(originals) if item.get("suggestion")]
             if edit else (list(range(IMAGES_PER_GENERATION)) if request.backgroundId else []))
    count = len(indices)
    execution.job["image_count"] = count
    feedback = getattr(execution, "banner_feedback", [])
    guidance = ("\nDesign improvements only, subordinate to organizer requirements: "
                + " ".join(feedback)) if feedback else ""
    scene = {}
    if count:
        scene = await write_banner_scene(execution, request.brief + guidance, registry) or {}
    directions = scene.get("directions") or _fallback_directions(request.brief)
    exact = None if wants_no_text(request.brief) else _fallback_poster(request.brief, limit=300)
    poster = scene.get("poster") or _fallback_poster(request.brief)

    def prompt(index, lettered):
        item = directions[index]
        change = ai_items[index].get("suggestion") if edit else None
        instruction = f"Design adjustment for this option only: {change}. " if change else ""
        return build_image_prompt(
            request.brief, mood=request.constraints.tone,
            event_format=request.constraints.eventFormat, locale=request.locale,
            scene=f"{instruction}{item['style']}: {item['scene']}" + guidance,
            poster=poster if lettered and index < 2 else None,
        )

    prompts = {provider: [prompt(i, provider == "openai") for i in indices]
               for provider in ("openai", "cloudflare")}
    input_tokens = sum(estimate_input_tokens([{"content": prompt}]) for prompt in prompts["openai"])

    async def attempt(name, model, invoke):
        execution.check_time()
        if execution.pricing is None:
            raise BudgetUnavailable()
        price = execution.pricing.resolve(name, model, datetime.now(UTC), conservative=True)
        amount = price.image_cost(count)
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
                    execution.settle, reservation, price, *image_usage(name, price, reports, count),
                    exhausted=hold if isinstance(exc, ImageQuotaExhausted) else None,
                )
                if name != "cloudflare" or not isinstance(exc, ImageTransientError):
                    raise
                await asyncio.sleep(execution.retry_delay(exc))
            else:
                await asyncio.to_thread(
                    execution.settle, reservation, price,
                    *image_usage(name, price, result.usage_units, count),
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

    generated = []
    if count:
        result = await selection.generate_images(
            settings, client, prompts, count, execution.deadline, run_attempt=run_attempt,
        )
        if not result.images:
            raise ImageSafetyBlocked()
        provider = result.provider
        generated = result.images
        if edit and len(generated) != count:
            # A filtered image must never shift a correction onto another option.
            raise ImageSafetyBlocked()
    else:
        provider = edit["provider"] if edit else "pillow"
    execution.job["generated_count"] = len(generated)
    generation_id = execution.job["id"]
    replacements = dict(zip(indices, generated, strict=False))
    designs = []
    if request.backgroundId:
        try:
            if count and provider == "cloudflare" and exact:
                for index, img in replacements.items():
                    replacements[index] = (await asyncio.to_thread(
                        compose, img.data, exact, slots=[index]))[0]
            if slots:
                original = execution.background
                execution.photo_feedback = [
                    {"slot": i+1, "suggestion": originals[i]["suggestion"],
                     "previousStyle": originals[i].get("design")} for i in slots if edit]
                # Reuse the reviewed copy and positions. A contrast edit must not rewrite text.
                plan = None
                if edit and edit.get("photoPlan"):
                    plan = PhotoPlan.model_validate(edit["photoPlan"])
                elif exact and not edit:
                    plan = await asyncio.to_thread(banner_vision.plan, execution, request, original)
                execution.photo_plan = plan
                execution.rendered_facts = exact or {}
                execution.rendered_positions = {}
                extras = await asyncio.to_thread(
                    compose, original, exact, plan.layouts if plan else None,
                    brief=request.brief, copy=plan, alternate=bool(feedback),
                    adjustments=edit.get("adjustments", {}) if edit else {},
                    positions=execution.rendered_positions,
                    previous=[i.get("design") for i in originals], slots=slots, designs=designs,
                )
                offset = len(ai_items) if edit else len(generated)
                replacements.update({offset+i: img for i, img in zip(slots, extras, strict=True)})
        except (OSError, ValueError) as exc:
            raise ImageInvalidResponse() from exc
    if edit:
        for index, item in enumerate(items):
            if not item.get("suggestion"):
                replacements[index] = execution.retained[item["imageId"]]
    images = [(uuid4(), replacements[index]) for index in sorted(replacements)]
    ai_count = len(ai_items) if edit else len(generated)
    styles = {i: item.get("design") for i, item in enumerate(originals)}
    styles.update(zip(slots, designs, strict=True))
    execution.option_roles = [
        ("photo overlay" if exact else "unlettered photo") if i >= ai_count else
        "poster" if i < 2 and poster and not wants_no_text(request.brief)
        else "standalone art" for i in range(len(images))
    ]
    artifact = BannerArtifact.model_validate({
        "aiGenerated": True,
        "provider": provider,
        "images": [
            {
                "imageId": image_id,
                "design": styles.get(index - ai_count),
                **({"source": "AI_GENERATED" if index < ai_count else "USER_BACKGROUND"}
                   if request.backgroundId else {}),
                "url": f"{GENERATION_PATH}/{generation_id}/images/{image_id}",
                "expiresAt": utc_timestamp(execution.job["expires_at"]),
                "width": image.width,
                "height": image.height,
                "mimeType": image.mime_type,
            }
            for index, (image_id, image) in enumerate(images)
        ],
    }).model_dump(mode="json", exclude_none=True)
    return {
        "artifact": artifact,
        "missingFields": [],
        "suggestions": [],
        "assumptions": [],
        "warnings": ([{"code": "SAFETY_FILTERED"}]
                     if len(images) < IMAGES_PER_GENERATION else []),
    }, images, final_hold
