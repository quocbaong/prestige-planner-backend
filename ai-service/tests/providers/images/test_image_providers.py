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
OPENAI_KEY = "mock-openai-secret"
PRIVATE_BRIEF = "private sample theme"
PROMPT = build_image_prompt(PRIVATE_BRIEF)
NEURONS = Decimal("156.3")
SETTINGS = Settings(
    ai_image_cf_account_id="account-fixture",
    ai_image_cf_api_token=Secret(CF_TOKEN),
    openai_api_key=Secret(OPENAI_KEY),
    ai_daily_cost_limit=Decimal(5),
)
OPENAI = "api.openai.com"
CLOUDFLARE = "api.cloudflare.com"

# Klein's JPEG start-of-frame header with native 1280x720 dimensions.
JPEG = base64.b64encode(bytes.fromhex("ffd8 ffc0 000b 08 02d0 0500 01 01 11 00 ffd9")).decode()


def png_fixture(width=1536, height=864):
    def chunk(kind, data):
        return (
            struct.pack(">I", len(data)) + kind + data
            + struct.pack(">I", zlib.crc32(kind + data))
        )

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 0, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(17 * 9))) + chunk(b"IEND", b"")
    return base64.b64encode(png).decode()


PNG = png_fixture()


def cf_image():
    return httpx.Response(200, json={"success": True, "result": {"image": JPEG}})


def openai_image(png=PNG):
    return httpx.Response(200, json={
        "data": [{"b64_json": png}],
        "usage": {"input_tokens": 96, "output_tokens": 120,
                  "input_tokens_details": {"text_tokens": 96, "image_tokens": 0}},
    })


async def run_attempt(name, model, call):
    return await call(ImageModelConfig(model, NEURONS if name == "cloudflare" else None))


def generate(handler, *, openai=False, attempt=run_attempt, seconds=3, settings=SETTINGS,
             prompt=PROMPT):
    async def run():
        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            return await generate_images(
                replace(settings, ai_image_openai_enabled=openai),
                client, prompt, 4, datetime.now(UTC) + timedelta(seconds=seconds),
                run_attempt=attempt,
            )

    return asyncio.run(run())


@pytest.mark.parametrize("exhausted", [False, True])
def test_cloudflare_only_when_openai_disabled(monkeypatch, exhausted):
    calls = []

    def unexpected_openai(*args, **kwargs):
        pytest.fail("OpenAI was instantiated with the switch disabled")

    def handler(request):
        calls.append(request.url.host)
        if exhausted:
            return httpx.Response(429, json={"success": False, "errors": [{"code": 3036}]})
        return cf_image()

    monkeypatch.setattr(selection, "OpenAIImageProvider", unexpected_openai)
    assert choose(SETTINGS) == ("cloudflare",)
    if exhausted:
        with pytest.raises(ImageQuotaExhausted, match="^AI_QUOTA_EXCEEDED$"):
            generate(handler)
    else:
        assert generate(handler).provider == "cloudflare"
    assert calls == [CLOUDFLARE] * 4


def test_enabled_openai_without_a_key_uses_cloudflare_only():
    settings = replace(SETTINGS, ai_image_openai_enabled=True, openai_api_key=Secret("  "))
    assert choose(settings) == ("cloudflare",)
    assert choose(replace(settings, openai_api_key=Secret(OPENAI_KEY))) == ("openai", "cloudflare")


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
        assert request.headers["content-type"].startswith("multipart/form-data; boundary=")
        body = request.content.decode()
        assert f"name=\"prompt\"\r\n\r\n{PROMPT}" in body
        assert 'name="width"\r\n\r\n1280' in body
        assert 'name="height"\r\n\r\n720' in body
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
        ("image/jpeg", 1280, 720),
    }


def test_openai_request_parallelism_and_safe_logging(caplog):
    released = asyncio.Event()
    calls = []
    prompts = [f"{PROMPT} {index}" for index in range(4)]

    async def handler(request):
        assert request.method == "POST"
        assert str(request.url) == f"https://{OPENAI}/v1/images/generations"
        assert request.headers["authorization"] == f"Bearer {OPENAI_KEY}"
        body = json.loads(request.content)
        assert body == {
            "model": SETTINGS.ai_image_openai_model, "prompt": body["prompt"], "n": 1,
            "size": "1536x864", "quality": "low",
        }
        index = len(calls)
        calls.append(body["prompt"])
        if len(calls) == 4:
            released.set()
        await released.wait()
        if index == 1:
            return httpx.Response(400, json={"error": {
                "code": "moderation_blocked", "message": f"{OPENAI_KEY} {PROMPT}",
            }})
        return openai_image()

    with caplog.at_level(logging.DEBUG):
        result = generate(handler, openai=True, prompt={"openai": prompts, "cloudflare": []})
    assert sorted(calls) == prompts
    assert result.provider == "openai"
    assert result.filtered_count == 1
    assert len(result.images) == 3
    assert (result.images[0].mime_type, result.images[0].width, result.images[0].height) == (
        "image/png", 1536, 864,
    )
    assert result.images[0].data == base64.b64decode(PNG)
    assert [report.input_tokens for report in result.usage_units].count(96) == 3
    assert all(report.output_text_tokens in (0, None) for report in result.usage_units)
    assert "reason=moderation_blocked" in caplog.text
    for private in (OPENAI_KEY, CF_TOKEN, PRIVATE_BRIEF, PROMPT, PNG, JPEG):
        assert private not in caplog.text


@pytest.mark.parametrize("failure", [503, 429, "timeout", "billing"])
def test_openai_failure_restarts_entire_batch(failure):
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
            return openai_image()
        if failure == "timeout":
            raise httpx.ReadTimeout(PROMPT, request=request)
        if failure == "billing":
            return httpx.Response(400, json={"error": {"code": "billing_hard_limit_reached"}})
        return httpx.Response(failure, json={"error": {"code": "insufficient_quota"}})

    result = generate(handler, openai=True, attempt=accounting)
    assert calls == [OPENAI] * 4 + [CLOUDFLARE] * 4
    assert result.provider == "cloudflare"
    assert [image.data for image in result.images] == [base64.b64decode(JPEG)] * 4
    assert [report.images for report in failed_usage] == [1, None, 1, 1]


def test_openai_budget_rejection_falls_back_before_openai_requests():
    attempts = []

    async def accounting(name, model, call):
        attempts.append(name)
        if name == "openai":
            raise BudgetUnavailable("AI_BUDGET_UNAVAILABLE")
        return await run_attempt(name, model, call)

    def handler(request):
        assert request.url.host == CLOUDFLARE
        return cf_image()

    assert generate(handler, openai=True, attempt=accounting).provider == "cloudflare"
    assert attempts == ["openai", "cloudflare"]


def test_unset_budget_never_calls_either_provider():
    def handler(request):
        pytest.fail("Request sent with budget unset")

    with pytest.raises(BudgetUnavailable, match="^AI_BUDGET_UNAVAILABLE$"):
        generate(handler, openai=True, settings=replace(SETTINGS, ai_daily_cost_limit=None))


def test_openai_all_filtered_does_not_trigger_fallback():
    def handler(request):
        assert request.url.host == OPENAI
        return httpx.Response(400, json={"error": {"code": "moderation_blocked"}})

    with pytest.raises(ImageSafetyBlocked) as error:
        generate(handler, openai=True)
    assert error.value.retryable
    assert len(error.value.usage_units) == 4


@pytest.mark.parametrize("response", [
    httpx.Response(401, text=f"{OPENAI_KEY} {PROMPT}"),
    httpx.Response(403, json={"error": {"code": "organization_not_verified"}}),
    openai_image(png_fixture(1024, 1024)),
])
def test_openai_auth_or_wrong_size_does_not_trigger_fallback(response):
    def handler(request):
        assert request.url.host == OPENAI
        return response

    with pytest.raises(ImageInvalidResponse, match="^AI_OUTPUT_INVALID$"):
        generate(handler, openai=True)


def test_cloudflare_honors_deadline_and_normalizes_timeout():
    async def handler(request):
        await asyncio.Event().wait()

    with pytest.raises(ImageTransientError, match="^AI_PROVIDER_UNAVAILABLE$"):
        generate(handler, seconds=0.02)


def test_expired_deadline_sends_no_requests():
    def handler(request):
        pytest.fail("Request sent after the deadline")

    with pytest.raises(ImageTransientError):
        generate(handler, openai=True, seconds=-1)


@pytest.mark.parametrize("brief", ["", "A" * 8000])
def test_prompt_includes_server_instructions_after_scene(brief):
    prompt = build_image_prompt(brief, theme="Gala", mood="Warm", colours="Amber").lower()
    assert "theme: gala\nmood: warm\ncolours: amber" in prompt
    assert "purely visual event banner" in prompt
    assert "symbols resembling writing, or pseudo-text" in prompt
    assert len(prompt) <= 1800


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
    assert prompt.startswith("Scene: a tidy modern workspace with laptops")
    assert "Hội thảo" not in prompt and "Brief:" not in prompt
    assert "livestream" not in prompt
    online = build_image_prompt("Hạng mục: Âm nhạc", event_format="ONLINE", locale="vi-VN")
    assert "musical instruments resting on an empty stage" in online and "livestream" in online
    assert build_image_prompt("Hạng mục: lạ", locale="vi-VN").startswith(
        "Scene: an elegant empty event space")
    assert "Brief: Category: TECH" in build_image_prompt("Category: TECH", locale="en-US")


def test_poster_prompt_lays_out_only_given_fields_and_keeps_wish_as_guidance():
    poster = {"label": "HỘI THẢO", "headline": "CÔNG NGHỆ GIÁO DỤC 2027", "date": "22–23.01.2027",
              "time": None, "venue": "GEM Center", "highlights": ["Xu hướng EdTech", "Hỏi đáp"]}
    prompt = build_image_prompt("Yêu cầu hình ảnh: tông xanh lá", scene="3D: books", poster=poster)
    assert '- very large bold headline: "CÔNG NGHỆ GIÁO DỤC 2027"' in prompt
    assert '- info block with a calendar icon: "22–23.01.2027"' in prompt
    assert '- a row of 2 small line icons with captions: "Xu hướng EdTech", "Hỏi đáp"' in prompt
    assert "subtitle" not in prompt and "No people, no hands, no faces." in prompt
    assert "QR codes" in prompt
    assert prompt.endswith("(visual guidance only, never written as text): tông xanh lá")
    # Without a headline the poster is dropped and the text-free rule applies.
    assert build_image_prompt("x", poster={"headline": ""}).splitlines()[-1].startswith(
        "Create a purely visual event banner")
