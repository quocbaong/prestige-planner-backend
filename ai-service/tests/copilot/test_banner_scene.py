import asyncio
import json
import logging
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from threading import Event
from types import SimpleNamespace
from uuid import uuid4

import pytest

from app.config import Secret, Settings
from app.copilot import banner, banner_scene
from app.copilot.schemas import GENERATION_REQUEST
from app.orchestration.executor import model_for
from app.prompts.registry import COPILOT_PROMPTS_DIR, PROMPTS_DIR, PromptRegistry
from app.providers.base import GenerationResult, Usage
from app.providers.errors import OutputInvalidError, PermanentProviderError, TransientProviderError
from app.providers.images.base import Image, ImageResult
from app.providers.images.prompt import _RULES, _STYLE, build_image_prompt
from app.usage.pricing import BudgetUnavailable, Price

BRIEF = (
    "Tên sự kiện: Xưởng AI sáng tạo\nHạng mục: TECH\nHình thức: Trực tiếp\n"
    "Địa điểm: Phòng thực hành\nThời gian: 12/12/2026\nQuy mô dự kiến: 30\n"
    "Mô tả: Thực hành trí tuệ nhân tạo trên máy tính và robot nhỏ.\n"
    "Yêu cầu hình ảnh: Phong cách màu nước, xanh lá và cam, robot ở giữa."
)
SCENE = "A watercolour workshop with laptops showing abstract shapes and small robots, green and orange tones, a central robot framed by soft light."
DIRECTIONS = [
    {"style": "3D illustration", "scene": SCENE},
    {"style": "abstract graphic", "scene": "geometric shapes and flowing green and orange fields"},
    {"style": "editorial photo", "scene": "an anonymous close-up still life of workshop tools"},
    {"style": "minimal", "scene": "a simple robot silhouette with generous clean space"},
]
HEADLINE = "Xưởng AI sáng tạo"
SUBLINE = "12/12/2026 · Phòng thực hành"
SCENE_RESULT = {"headline": HEADLINE, "subline": SUBLINE, "directions": DIRECTIONS}
PRICE = Price("scene-test", Decimal(1), Decimal(1), Decimal(1), Decimal(1), None)
USAGE = Usage(100, 60, 0)


def response(text=None, **kwargs):
    return GenerationResult(text if text is not None else json.dumps(SCENE_RESULT),
                            [], "stop", USAGE, **kwargs)


@pytest.fixture
def setup_scene(monkeypatch):
    class Prompts:
        def register(self, prompts, active):
            return {key: uuid4() for key in prompts}

    registry = PromptRegistry(Prompts(), PROMPTS_DIR, {})
    calls, charges, factories = [], [], []
    outcome = [response()]

    def generate(*args):
        calls.append(args)
        value = outcome[0]
        if isinstance(value, Exception):
            raise value
        return value

    def provider(settings):
        factories.append(settings)
        return SimpleNamespace(generate=generate)

    def budget(price, amount, invoke, *, deadline):
        charges.append((price, amount, deadline))
        return invoke()

    monkeypatch.setattr(banner_scene, "get_inference_provider", provider)
    execution = SimpleNamespace(
        settings=Settings(ai_daily_cost_limit=Decimal(5), deepseek_api_key=Secret("test")),
        pricing=SimpleNamespace(resolve=lambda *_a, **_k: PRICE),
        deadline=datetime.now(UTC) + timedelta(seconds=90), text_executor=None,
        check_time=lambda: None, call_scene_text=budget,
        job={"id": uuid4(), "expires_at": datetime.now(UTC) + timedelta(days=1)},
    )
    return execution, registry, calls, charges, factories, outcome


@pytest.mark.parametrize("provider", ["deepseek", "gemini"])
def test_specific_scene_and_user_wish_reach_image_prompt(setup_scene, monkeypatch, provider):
    execution, registry, calls, charges, factories, _ = setup_scene
    execution.settings = replace(execution.settings, ai_provider=provider, gemini_api_key=Secret("test"))
    image_prompts = []

    async def images(settings, client, prompt, count, deadline, **kwargs):
        image_prompts.append(prompt)
        assert calls  # The text step precedes the image call.
        return ImageResult([Image(b"image", "image/jpeg", 1280, 720)], 3, "cloudflare", ())

    monkeypatch.setattr(banner.selection, "generate_images", images)
    request = GENERATION_REQUEST.validate_python({"type": "BANNER", "brief": BRIEF, "locale": "vi-VN", "timezone": "Asia/Ho_Chi_Minh"})
    result, _, _ = asyncio.run(banner.generate_banner(execution, request, None, registry=registry))
    assert result["artifact"]["provider"] == "cloudflare"
    lettered = image_prompts[0]["openai"]
    image_prompts[0] = image_prompts[0]["cloudflare"]
    assert len(image_prompts[0]) == len(lettered) == 4
    assert all(f'title "{HEADLINE}", and below it a smaller line "{SUBLINE}"' in prompt
               and "pseudo-text" not in prompt for prompt in lettered)
    assert any(SCENE in prompt for prompt in image_prompts[0])
    assert "modern technology conference hall" not in "\n".join(image_prompts[0])
    assert all("Phong cách màu nước, xanh lá và cam, robot ở giữa." in prompt
               for prompt in image_prompts[0])
    messages, tools, schema, deadline, budget, model = calls[0]
    assert json.loads(messages[1]["content"])["untrusted_data"]["brief"] == BRIEF
    assert BRIEF not in messages[0]["content"]
    assert tools is None and schema["additionalProperties"] is False
    direction_ref = schema["properties"]["directions"]["items"]["$ref"].split("/")[-1]
    direction_schema = schema["$defs"][direction_ref]["properties"]
    assert set(direction_schema) == {"style", "scene"}
    assert {"headline", "subline", "directions"} == set(schema["properties"])
    assert schema["properties"]["directions"]["minItems"] == 4
    assert schema["properties"]["directions"]["maxItems"] == 4
    assert model.model == model_for(execution.settings, provider) and not model.thinking
    assert budget.max_output_tokens == banner_scene.SCENE_TOKENS
    assert charges[0][0] == PRICE and charges[0][1] > 0
    assert 0 < (deadline - datetime.now(UTC)).total_seconds() <= 20
    assert factories[0].ai_provider_timeout_seconds <= 20
    assert all(prompt.splitlines()[-1] == _RULES for prompt in image_prompts[0])


@pytest.mark.parametrize("outcome,reason", [
    (PermanentProviderError("AI_PROVIDER_UNAVAILABLE"), "provider_error"),
    (TransientProviderError("AI_TIMEOUT"), "timeout"),
    (OutputInvalidError(USAGE), "invalid_output"),
    (BudgetUnavailable(), "budget_unavailable"),
    (RuntimeError("private provider content"), "unavailable"),
    (response("not JSON"), "invalid_output"),
    (response('{"scene":""}'), "invalid_output"),
    (response('{"scene":"   "}'), "invalid_output"),
    (response('{"scene":123}'), "invalid_output"),
    (response('{"scene":"one","extra":true}'), "invalid_output"),
    (response('{"scene":"one","scene":"two"}'), "invalid_output"),
    (response(json.dumps({"scene": "x" * 601})), "invalid_output"),
    (replace(response(), finish_reason="length"), "invalid_output"),
    (replace(response(), tool_calls=[{"name": "bad"}]), "invalid_output"),
    (replace(response(), usage=Usage(100, 401, 0)), "invalid_output"),
])
def test_every_scene_failure_still_generates_category_banner(setup_scene, monkeypatch, caplog, outcome, reason):
    execution, registry, _, _, _, results = setup_scene
    results[0] = outcome
    prompts = []

    async def images(settings, client, prompt, *args, **kwargs):
        prompts.append(prompt)
        return ImageResult([Image(b"image", "image/jpeg", 1280, 720)], 3, "cloudflare", ())

    monkeypatch.setattr(banner.selection, "generate_images", images)
    request = GENERATION_REQUEST.validate_python({"type": "BANNER", "brief": BRIEF, "locale": "vi-VN", "timezone": "Asia/Ho_Chi_Minh"})
    with caplog.at_level(logging.INFO):
        asyncio.run(banner.generate_banner(execution, request, None, registry=registry))
    # Without a scene there is no grounded title, so OpenAI also gets the text-free rule.
    assert all(prompt.splitlines()[-1] == _RULES for prompt in prompts[0]["openai"])
    prompts[0] = prompts[0]["cloudflare"]
    assert len(prompts[0]) == 4
    assert prompts[0][0].startswith("Scene: 3D illustration:")
    assert f"reason={reason}" in caplog.text
    assert BRIEF not in caplog.text and "private provider content" not in caplog.text


@pytest.mark.parametrize("contact", ["guest@example.com", "090 123 4567", "+84 912 345 678"])
def test_contact_brief_never_calls_text_provider(setup_scene, caplog, contact):
    execution, registry, calls, charges, factories, _ = setup_scene
    with caplog.at_level(logging.INFO):
        scene = asyncio.run(banner_scene.write_banner_scene(execution, BRIEF + "\n" + contact, registry))
    assert scene is None and calls == charges == factories == []
    assert "reason=contact_data" in caplog.text and contact not in caplog.text


@pytest.mark.parametrize("missing", ["pricing", "limit", "registry"])
def test_unavailable_configuration_skips_provider(setup_scene, missing):
    execution, registry, calls, charges, factories, _ = setup_scene
    if missing == "pricing":
        execution.pricing = None
    elif missing == "limit":
        execution.settings = replace(execution.settings, ai_daily_cost_limit=None)
    else:
        registry = None
    assert asyncio.run(banner_scene.write_banner_scene(execution, BRIEF, registry)) is None
    assert calls == charges == factories == []


def test_outer_timeout_falls_back_without_waiting_for_late_thread(setup_scene, monkeypatch, caplog):
    execution, registry, _, _, _, _ = setup_scene
    finished = Event()

    def delayed(*args):
        finished.wait(1)
        return SCENE

    monkeypatch.setattr(banner_scene, "_write_scene", delayed)
    monkeypatch.setattr(banner_scene, "SCENE_SECONDS", 0.02)

    async def run():
        try:
            assert await banner_scene.write_banner_scene(execution, BRIEF, registry) is None
            assert not finished.is_set()
        finally:
            finished.set()

    with caplog.at_level(logging.INFO):
        asyncio.run(run())
    assert "reason=timeout" in caplog.text


def test_scene_deadline_never_exceeds_banner_deadline(setup_scene):
    execution, registry, calls, *_ = setup_scene
    execution.deadline = datetime.now(UTC) + timedelta(seconds=2)
    assert asyncio.run(banner_scene.write_banner_scene(execution, BRIEF, registry)) == SCENE_RESULT
    assert calls[0][3] == execution.deadline


@pytest.mark.parametrize("headline,subline,expected", [
    (HEADLINE, "15/12/2026 · Phòng thực hành", (HEADLINE, None)),  # invented date dropped
    ("Xưởng AI 2030", SUBLINE, (None, None)),  # invented number drops all lettering
    (None, SUBLINE, (None, None)),
    (HEADLINE, None, (HEADLINE, None)),
])
def test_lettering_keeps_only_numbers_from_the_brief(setup_scene, headline, subline, expected):
    execution, registry, _, _, _, outcome = setup_scene
    outcome[0] = response(json.dumps({**SCENE_RESULT, "headline": headline, "subline": subline}))
    scene = asyncio.run(banner_scene.write_banner_scene(execution, BRIEF, registry))
    assert (scene["headline"], scene["subline"]) == expected
    assert scene["directions"] == DIRECTIONS


def test_expired_banner_skips_scene_provider(setup_scene):
    execution, registry, calls, charges, factories, _ = setup_scene

    def expired():
        raise TransientProviderError("AI_TIMEOUT")

    execution.check_time = expired
    assert asyncio.run(banner_scene.write_banner_scene(execution, BRIEF, registry)) is None
    assert calls == charges == factories == []


@pytest.mark.parametrize("scene", [None, SCENE, "long scene " * 1000])
def test_rules_are_last_inside_cap_and_style_is_kept(scene):
    prompt = build_image_prompt("Category: TECH\n" + "brief " * 2000, scene=scene,
                                theme="Workshop", mood="Warm", colours="Green", locale="en-US")
    assert len(prompt) <= 1800 and prompt.splitlines()[-1] == _RULES
    assert _STYLE in prompt and "Theme: Workshop\nMood: Warm\nColours: Green" in prompt
    if scene:
        assert "Brief:" not in prompt and "modern technology conference hall" not in prompt


def test_banner_prompt_v3_is_registered_immutable_lf_and_requests_four_directions(setup_scene):
    _, registry, *_ = setup_scene
    data = (COPILOT_PROMPTS_DIR / "BANNER" / "v3.md").read_bytes()
    assert bytes([13]) not in data
    assert registry.pin_for_run("copilot.BANNER")[1] == data.decode("utf-8")
    text = data.decode("utf-8")
    assert "four distinct entries" in text and "pseudo-text" in text
    assert "organizer's image requirements first" in text
    assert "headline is the event name in Vietnamese" in text
    assert "Never invent dates, numbers, venues" in text
