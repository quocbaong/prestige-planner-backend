import asyncio
import base64
import json
import logging
import struct
import zlib
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from decimal import Decimal

import httpx
import pytest
from app.config import Secret, Settings
from app.providers.images import selection
from app.providers.images.base import (
    ImageInvalidResponse,
    ImageModelConfig,
    ImageQuotaExhausted,
    ImageSafetyBlocked,
    ImageTransientError,
)
from app.providers.images.prompt import build_image_prompt
from app.providers.images.selection import choose, generate_images
from app.usage.pricing import BudgetUnavailable

CF_TOKEN = "mock-cloudflare-secret"
GOOGLE_KEY = "mock-gemini-secret"
PRIVATE_BRIEF = "private sample theme"
PROMPT = build_image_prompt(PRIVATE_BRIEF)
NEURONS = Decimal("57.6")
SETTINGS = Settings(
    ai_image_cf_account_id="account-fixture",
    ai_image_cf_api_token=Secret(CF_TOKEN),
    gemini_api_key=Secret(GOOGLE_KEY),
    ai_daily_cost_limit=Decimal(5),
)
GOOGLE = "generativelanguage.googleapis.com"
CLOUDFLARE = "api.cloudflare.com"

# FLUX's JPEG start-of-frame header with 1024x1024 dimensions.
JPEG = base64.b64encode(bytes.fromhex("ffd8 ffc0 000b 08 0400 0400 01 01 11 00 ffd9")).decode()


def png_fixture():
    def chunk(kind, data):
        return (
            struct.pack(">I", len(data)) + kind + data
            + struct.pack(">I", zlib.crc32(kind + data))
        )

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", 16, 9, 8, 0, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(17 * 9))) + chunk(b"IEND", b"")
    return base64.b64encode(png).decode()


PNG = png_fixture()


def cf_image():
    return httpx.Response(200, json={"success": True, "result": {"image": JPEG}})


def google_image():
    return httpx.Response(200, json={
        "candidates": [{
            "content": {"parts": [
                {"text": "ignored"},
                {"inlineData": {"data": PNG, "mimeType": "image/png"}},
            ]},
        }],
        "usageMetadata": {
            "promptTokenCount": 23,
            "thoughtsTokenCount": 2,
            "candidatesTokensDetails": [{"modality": "IMAGE", "tokenCount": 1120}],
        },
    })


async def run_attempt(name, model, call):
    return await call(ImageModelConfig(model, NEURONS if name == "cloudflare" else None))


def generate(handler, *, google=False, attempt=run_attempt, seconds=3, settings=SETTINGS):
    async def run():
        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            return await generate_images(
                replace(settings, ai_image_google_enabled=google),
                client, PROMPT, 4, datetime.now(UTC) + timedelta(seconds=seconds),
                run_attempt=attempt,
            )

    return asyncio.run(run())


@pytest.mark.parametrize("exhausted", [False, True])
def test_cloudflare_only_when_google_disabled(monkeypatch, exhausted):
    calls = []

    def unexpected_google(*args, **kwargs):
        pytest.fail("Google was instantiated with the switch disabled")

    def handler(request):
        calls.append(request.url.host)
        if exhausted:
            return httpx.Response(429, json={"success": False, "errors": [{"code": 3036}]})
        return cf_image()

    monkeypatch.setattr(selection, "GoogleImageProvider", unexpected_google)
    assert choose(SETTINGS) == ("cloudflare",)
    if exhausted:
        with pytest.raises(ImageQuotaExhausted, match="^AI_QUOTA_EXCEEDED$"):
            generate(handler)
    else:
        assert generate(handler).provider == "cloudflare"
    assert calls == [CLOUDFLARE] * 4


def test_cloudflare_request_parallelism_and_safety():
    released = asyncio.Event()
    calls = []

    async def handler(request):
        assert request.method == "POST"
        assert str(request.url) == (
            f"https://{CLOUDFLARE}/client/v4/accounts/account-fixture"
            f"/ai/run/{SETTINGS.ai_image_cf_model}"
        )
        assert request.headers["authorization"] == f"Bearer {CF_TOKEN}"
        assert json.loads(request.content) == {
            "prompt": f"{PROMPT}. main subject in the center band", "steps": 4,
        }
        index = len(calls)
        calls.append(request)
        if len(calls) == 4:
            released.set()
        await released.wait()
        if index == 2:
            return httpx.Response(400, json={"success": False, "errors": [{"code": 3030}]})
        return cf_image()

    result = generate(handler)
    assert len(calls) == 4
    assert len(result.images) == 3
    assert result.filtered_count == 1
    assert result.provider == "cloudflare"
    assert sum(report.neurons or 0 for report in result.usage_units) == 3 * NEURONS
    assert {(image.mime_type, image.width, image.height) for image in result.images} == {
        ("image/jpeg", 1024, 1024),
    }


def test_google_request_parallelism_and_safe_logging(caplog):
    released = asyncio.Event()
    calls = []

    async def handler(request):
        assert request.method == "POST"
        assert str(request.url) == (
            f"https://{GOOGLE}/v1/models/{SETTINGS.ai_image_google_model}:generateContent"
        )
        assert request.headers["x-goog-api-key"] == GOOGLE_KEY
        assert json.loads(request.content) == {
            "contents": [{"parts": [{"text": PROMPT}]}],
            "generationConfig": {
                "responseModalities": ["IMAGE"],
                "imageConfig": {"aspectRatio": "16:9", "imageSize": "1K"},
            },
        }
        index = len(calls)
        calls.append(request)
        if len(calls) == 4:
            released.set()
        await released.wait()
        if index == 1:
            return httpx.Response(200, json={"promptFeedback": {"blockReason": "SAFETY"}})
        if index == 2:
            return httpx.Response(200, json={"candidates": [{
                "finishReason": "IMAGE_SAFETY",
                "content": {"parts": [{"text": PROMPT}]},
            }], "promptFeedback": {"blockReason": f"{GOOGLE_KEY} {PNG}"}})
        return google_image()

    with caplog.at_level(logging.DEBUG):
        result = generate(handler, google=True)
    assert len(calls) == 4
    assert result.provider == "google"
    assert result.filtered_count == 2
    assert len(result.images) == 2
    assert (result.images[0].mime_type, result.images[0].width, result.images[0].height) == (
        "image/png", 16, 9,
    )
    assert result.images[0].data == base64.b64decode(PNG)
    assert result.usage_units[0].input_tokens == 23
    assert result.usage_units[0].output_text_tokens == 2
    assert "block_reason=SAFETY" in caplog.text
    assert "finish_reason=IMAGE_SAFETY" in caplog.text
    for private in (GOOGLE_KEY, CF_TOKEN, PRIVATE_BRIEF, PROMPT, PNG, JPEG):
        assert private not in caplog.text
    assert repr(result.images[0].data) not in caplog.text


@pytest.mark.parametrize("failure", [503, 429, "timeout", "billing"])
def test_google_failure_restarts_entire_batch(failure):
    calls = []
    failed_usage = []

    async def accounting(name, model, call):
        try:
            return await run_attempt(name, model, call)
        except ImageTransientError as exc:
            failed_usage.extend(exc.usage_units)
            raise

    def handler(request):
        calls.append(request.url.host)
        if request.url.host == CLOUDFLARE:
            return cf_image()
        if len(calls) != 2:
            return google_image()
        if failure == "timeout":
            raise httpx.ReadTimeout(PROMPT, request=request)
        if failure == "billing":
            return httpx.Response(400, json={
                "error": {"status": "FAILED_PRECONDITION", "message": "Enable billing."},
            })
        return httpx.Response(failure)

    result = generate(handler, google=True, attempt=accounting)
    assert calls == [GOOGLE] * 4 + [CLOUDFLARE] * 4
    assert result.provider == "cloudflare"
    assert [image.data for image in result.images] == [base64.b64decode(JPEG)] * 4
    assert [report.images for report in failed_usage] == [1, None, 1, 1]


def test_google_budget_rejection_falls_back_before_google_requests():
    attempts = []

    async def accounting(name, model, call):
        attempts.append(name)
        if name == "google":
            raise BudgetUnavailable("AI_BUDGET_UNAVAILABLE")
        return await run_attempt(name, model, call)

    def handler(request):
        assert request.url.host == CLOUDFLARE
        return cf_image()

    assert generate(handler, google=True, attempt=accounting).provider == "cloudflare"
    assert attempts == ["google", "cloudflare"]


def test_unset_budget_never_calls_either_provider():
    def handler(request):
        pytest.fail("Request sent with budget unset")

    with pytest.raises(BudgetUnavailable, match="^AI_BUDGET_UNAVAILABLE$"):
        generate(handler, google=True, settings=replace(SETTINGS, ai_daily_cost_limit=None))


def test_google_all_filtered_does_not_trigger_fallback():
    def handler(request):
        assert request.url.host == GOOGLE
        return httpx.Response(200, json={"candidates": [{"finishReason": "NO_IMAGE"}]})

    with pytest.raises(ImageSafetyBlocked) as error:
        generate(handler, google=True)
    assert error.value.retryable
    assert len(error.value.usage_units) == 4


@pytest.mark.parametrize("status", [401, 403])
def test_google_auth_failure_does_not_trigger_fallback(status):
    def handler(request):
        assert request.url.host == GOOGLE
        return httpx.Response(status, text=f"{GOOGLE_KEY} {PROMPT} {PNG}")

    with pytest.raises(ImageInvalidResponse, match="^AI_OUTPUT_INVALID$"):
        generate(handler, google=True)


def test_cloudflare_honors_deadline_and_normalizes_timeout():
    async def handler(request):
        await asyncio.Event().wait()

    with pytest.raises(ImageTransientError, match="^AI_PROVIDER_UNAVAILABLE$"):
        generate(handler, seconds=0.02)


def test_expired_deadline_sends_no_requests():
    def handler(request):
        pytest.fail("Request sent after the deadline")

    with pytest.raises(ImageTransientError):
        generate(handler, google=True, seconds=-1)


@pytest.mark.parametrize("brief", ["", "A" * 8000])
def test_prompt_includes_server_instructions_after_scene(brief):
    prompt = build_image_prompt(brief, theme="Gala", mood="Warm", colours="Amber").lower()
    assert "theme: gala\nmood: warm\ncolours: amber" in prompt
    assert "purely visual scene, no text, no letters, no numbers, no logos, no signage" in prompt
    assert "no text, no letters, no logos, no brand marks, no real or famous people" in prompt
    assert len(prompt + ". main subject in the center band") <= 2048


def test_cold_model_gets_the_image_timeout_not_a_20_second_cap():
    # A cold FLUX model took 58 s live on 2026-11-30; the old fixed 20 s cap failed every banner.
    timeouts = []

    def handler(request):
        timeouts.append(request.extensions["timeout"]["read"])
        return cf_image()

    generate(handler, seconds=120)
    assert timeouts and all(88 <= value <= 90 for value in timeouts)


def test_vietnamese_brief_becomes_an_english_category_scene():
    brief = "Tên sự kiện: Hội thảo công nghệ AI\nHạng mục: Công nghệ\nHình thức: Trực tiếp (Offline)"
    prompt = build_image_prompt(brief, event_format="OFFLINE", locale="vi-VN")
    assert prompt.startswith("Scene: a modern technology conference hall")
    assert "Hội thảo" not in prompt and "Brief:" not in prompt
    assert "livestream" not in prompt
    online = build_image_prompt("Hạng mục: Âm nhạc", event_format="ONLINE", locale="vi-VN")
    assert "live music concert" in online and "livestream" in online
    assert build_image_prompt("Hạng mục: lạ", locale="vi-VN").startswith(
        "Scene: a vibrant event venue")
    assert "Brief: Category: TECH" in build_image_prompt("Category: TECH", locale="en-US")
