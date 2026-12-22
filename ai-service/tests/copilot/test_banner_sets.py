import asyncio
import json
import os
from base64 import b64encode
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from io import BytesIO
from types import SimpleNamespace
from uuid import UUID, uuid4

import httpx
import psycopg
import pytest
from app.config import Secret, Settings
from app.copilot import banner, banner_vision, service, worker
from app.copilot.banner_composer import (
    SIZE,
    Layout,
    _facts,
    _venue_lines,
    compose,
    encode,
    normalize,
)
from app.copilot.purge import purge_backgrounds
from app.copilot.schemas import GENERATION_REQUEST
from app.core.errors import AiError
from app.orchestration.crypto import ResultCipher
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.providers.base import GenerationResult, Usage
from app.providers.images.base import Image as Asset
from app.usage.pricing import Price, Pricing
from PIL import Image
from psycopg import sql
from psycopg_pool import ConnectionPool

BRIEF = ("Tên sự kiện: AI thực chiến\nĐịa điểm: Hội trường E4, IUH\n"
         "Thời gian: 08:00 - 12:00, 16/01/2027")
BODY = dict(type="BANNER", locale="vi-VN", timezone="Asia/Ho_Chi_Minh", brief=BRIEF)
PHOTO = encode(Image.new("RGB", (960, 540), "#4895aa"))
PRICE = Price("testing", *(Decimal(1) for _ in range(5)), image=Decimal(".01"))


@pytest.mark.parametrize("size", [(480, 900), (900, 480), (600, 600)])
def test_compose_preserves_photo_and_varies_design(size):
    source = Image.new("RGB", size, "orange")
    data = normalize(encode(source))
    first, second, third, fourth = compose(data, banner._fallback_poster(BRIEF))
    assert len({item.data for item in (first, second, third, fourth)}) == 4
    for item in (first, second, third, fourth):
        assert Image.open(BytesIO(item.data)).size == SIZE
        assert item.mime_type == "image/jpeg"
    assert source.getpixel((0, 0)) == (255, 165, 0)


@pytest.mark.parametrize("side", ["left", "right"])
@pytest.mark.parametrize("strength", ["medium", "strong"])
def test_dynamic_overlay_keeps_photo_visible_between_lines(side, strength):
    layout = Layout(position=side, accent="#FFA020", font="sans", overlay=strength)
    data = encode(Image.new("RGB", SIZE, "white"))
    item, = compose(data, {"headline": "AI"}, [layout]*4, slots=[1])
    with Image.open(BytesIO(item.data)) as photo:
        # Retain photo detail while giving white type a dark enough backdrop.
        x = 190 if side == "left" else 1346
        pixel = photo.getpixel((x, 610))
        assert min(pixel) > 65 and max(pixel) < 135
        assert min(photo.getpixel((1536-x, 540))) > 245


@pytest.mark.parametrize(("width", "size"), [(558, 25), (671, 37), (476, 31), (723, 32)])
@pytest.mark.parametrize("separator", [", ", " - ", " – ", "\n"])
def test_venue_groups_room_and_school(width, size, separator):
    parts = ["Hội trường E4", "Trường Đại học Công nghiệp TP.HCM"]
    face, lines = _venue_lines(separator.join(parts), width, size)
    assert lines == parts
    assert all(face.getlength(line) <= width for line in lines)


def test_optional_copy_is_limited_to_supplied_facts():
    copy = SimpleNamespace(label="Workshop", subtitle="Không có trong mô tả",
                           audience="sinh viên", highlights=["Đồ án", "Đồ án", "Quà tặng"])
    facts = _facts("Workshop cho sinh viên: Đồ án\nYêu cầu hình ảnh: Quà tặng", copy)
    assert facts == ("Workshop", "", "sinh viên", ["Đồ án"])


def test_reject_partial_title_and_form_metadata_from_real_workshop():
    brief = ("Tên sự kiện: AI thực chiến cho sinh viên\nHạng mục: Công nghệ\n"
             "Mô tả: Workshop dành cho sinh viên, thực hành nhóm và kiểm chứng nguồn.")
    copy = SimpleNamespace(label="AI thực chiến cho sinh v", subtitle="Hạng mục: Công nghệ",
                           audience="sinh v", highlights=["Công nghệ", "thực hành nhóm"])
    assert _facts(brief, copy) == ("Workshop", "", "", ["thực hành nhóm"])
    assert _facts(brief.replace("Workshop", "Sự kiện"), copy)[0] == ""


def test_repeated_headline_and_audience_are_not_secondary_copy():
    title = "AI thực chiến cho sinh viên"
    copy = SimpleNamespace(subtitle=f"Workshop “{title}”", audience="sinh viên",
                           highlights=["AI thực chiến", "thực hành nhóm"])
    brief = f"Mô tả: {copy.subtitle} có phần thực hành nhóm"
    assert _facts(brief, copy, title) == ("Workshop", "", "", ["thực hành nhóm"])


def test_photo_review_cannot_invent_missing_venue():
    with pytest.raises(ValueError):
        banner_vision.PhotoReview.model_validate({"reviews": [
            {"bannerIndex": 4, "suggestion": "Thiếu địa điểm", "action": "add_venue"}]})


def test_validation_and_no_text():
    with pytest.raises(ValueError):
        normalize(b"")
    with pytest.raises(OSError):
        normalize(b"<svg/>")
    plain, shaded, third, fourth = compose(PHOTO, None)
    assert len({i.data for i in (plain, shaded, third, fourth)}) == 4
    assert plain.data != shaded.data
    assert plain.data != compose(PHOTO, banner._fallback_poster(BRIEF))[0].data


def test_optional_review_is_set_wide_and_non_blocking(monkeypatch):
    calls = []
    execution = SimpleNamespace(store=SimpleNamespace(save_review=lambda *a: calls.append(a)),
                                job={}, background=PHOTO)
    request = GENERATION_REQUEST.validate_python(dict(BODY, backgroundId=str(uuid4())))
    images = [(uuid4(), Asset(PHOTO, "image/jpeg", 960, 540)) for _ in range(4)]
    sizes = []

    def review(_, __, pictures, **kwargs):
        sizes.append(len(pictures))
        return banner_vision.Review(reviews=[])

    monkeypatch.setattr(banner_vision, "analyze", review)
    result = {"artifact": {}, "suggestions": []}
    banner_vision.review_set(execution, request, images, result)
    assert sizes == [5] and len(calls) == 1
    assert result == {"artifact": {"reviewStatus": "DONE"}, "suggestions": []}

    def focused(*args, **kwargs):
        return banner_vision.Review(reviews=[
            {"bannerIndex": 2, "suggestion": "Tăng tương phản"},
            {"bannerIndex": 2, "suggestion": "Trùng"},
            {"bannerIndex": 4, "suggestion": "Ảnh tham chiếu"},
        ])

    monkeypatch.setattr(banner_vision, "analyze", focused)
    partial = {"artifact": {"images": [{}, {}, {}]}, "suggestions": []}
    banner_vision.review_set(execution, request, images[:3], partial)
    assert partial["artifact"]["images"] == [{}, {"suggestion": "Tăng tương phản"}, {}]
    assert partial["suggestions"] == ["Banner 2 · Tăng tương phản"]

    def outage(*a, **kw):
        raise TimeoutError()

    monkeypatch.setattr(banner_vision, "analyze", outage)
    banner_vision.review_set(execution, request, images, result)
    assert result["artifact"]["reviewStatus"] == "UNAVAILABLE"
    assert result["suggestions"] == []


@pytest.mark.parametrize("scenario", ["ok", "timeout", "quota", "bad_json", "refused", "both_down"])
def test_openai_first_set_review_and_fallback(monkeypatch, scenario):
    settings = Settings(openai_api_key=Secret("local-test"), gemini_api_key=Secret("test"))
    calls, usage = [], []
    request = GENERATION_REQUEST.validate_python(BODY)
    output = json.dumps({"reviews": []})

    def respond(url, **kwargs):
        calls.append("openai")
        assert url == "https://api.openai.com/v1/responses"
        data = kwargs["json"]
        assert data["store"] is False and data["model"] == "gpt-5.4-mini"
        assert data["text"]["format"]["strict"]
        content = data["input"][0]["content"]
        assert len(content) == 5 and content[0]["type"] == "input_text"
        for image in content[1:]:
            assert image["image_url"].startswith("data:image/jpeg;base64,")
            assert b64encode(PHOTO).decode() not in image["image_url"]
        if scenario == "timeout":
            raise httpx.ReadTimeout("test")
        if scenario in {"quota", "both_down"}:
            return httpx.Response(429)
        part = {"type": "output_text", "text": "{" if scenario == "bad_json" else output}
        if scenario == "refused":
            part = {"type": "refusal"}
        return httpx.Response(200, json={
            "status": "completed", "output": [{"type": "message", "content": [part]}],
            "usage": {"input_tokens": 2400, "output_tokens": 45,
                      "input_tokens_details": {"cached_tokens": 100}},
        })

    def gemini(self, *args, images):
        calls.append("gemini")
        assert len(images) == 4 and args[5].model == "gemini-3.8-flash"
        if scenario == "both_down":
            raise banner_vision.ProviderError("AI_PROVIDER_UNAVAILABLE", retryable=True)
        return GenerationResult(output, [], "stop", Usage(100, 30, 0))

    def invoke(price, amount, call, *, deadline, review):
        assert amount > 0 and review
        result = call()
        usage.append(result.usage)
        return result

    monkeypatch.setattr(httpx, "post", respond)
    monkeypatch.setattr(banner_vision.GeminiProvider, "generate", gemini)
    execution = SimpleNamespace(settings=settings,
                                pricing=Pricing.load("config/pricing.example.json"),
                                job={"expires_at": datetime.now(UTC) + timedelta(hours=1)},
                                call_scene_text=invoke)
    result = banner_vision.analyze(execution, request, [PHOTO] * 4, review=True)
    assert (result is None) == (scenario in {"refused", "both_down"})
    assert calls == (["openai"] if scenario in {"ok", "refused"} else ["openai", "gemini"])
    if scenario == "ok":
        assert usage == [Usage(2400, 45, 0, cached_input_tokens=100)]


@pytest.mark.integration
@pytest.mark.parametrize("use_openai", [False, True])
def test_private_reference_full_job_review_and_regeneration(monkeypatch, use_openai):
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "banner_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as conn:
        conn.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            conn.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(conn, load_migrations(MIGRATIONS_DIR))
            run_flow(monkeypatch, dsn, schema, conn, use_openai)
        finally:
            conn.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


def run_flow(monkeypatch, dsn, schema, conn, use_openai):
    def pool(*args):
        return ConnectionPool(dsn, kwargs={"options": "-c search_path=" + schema},
                              min_size=1, max_size=3, open=False)
    monkeypatch.setattr(service, "create_pool", pool)
    secret = b64encode(os.urandom(32)).decode()
    settings = Settings(ai_result_encryption_key=Secret(secret), ai_daily_cost_limit=Decimal(5),
                        gemini_api_key=Secret("" if use_openai else "test"),
                        ai_image_openai_enabled=True,
                        openai_api_key=Secret("test" if use_openai else ""))
    domain = service.GenerationService(settings)
    owner = str(uuid4())
    background = domain.upload_background(owner, PHOTO)
    bid = UUID(background["id"])
    assert domain.background(owner, bid)
    with pytest.raises(AiError):
        domain.background("other", bid)
    payload = dict(BODY, backgroundId=str(bid))
    with pytest.raises(AiError):
        domain.create("other", "background-key", payload)
    assert domain.quota(owner)["banner"]["used"] == 0
    row, _ = domain.create(owner, "first-key", payload)
    sizes = []

    targets = [3] if use_openai else [1, 3]
    batches = []

    def vision(self, *args, images):
        sizes.append(len(images))
        data = ({"layouts": [
            {"position": pos, "accent": "#ff8800", "font": "sans", "overlay": "strong"}
            for pos in ("left", "right", "bottom", "left")],
            "subtitle": "", "audience": "", "highlights": []}
            if len(images) == 1 else {
                "reviews": [{"bannerIndex": i, "action": "contrast"} for i in targets]})
        return GenerationResult(json.dumps(data), [], "stop", Usage(100, 30, 0))

    async def generate(settings, client, prompts, count, deadline, *, run_attempt):
        batches.append(count)
        pytest.fail("Photo layouts must never call an image generation provider")

    if use_openai:
        def openai(key, messages, schema, images, model, deadline, tokens):
            assert model == "gpt-5.4-mini"
            return vision(None, images=images)
        monkeypatch.setattr(banner_vision.openai_vision, "generate", openai)
    monkeypatch.setattr(banner_vision.GeminiProvider, "generate", vision)
    monkeypatch.setattr(banner.selection, "generate_images", generate)
    with pool() as db:
        store = worker.JobStore(db, ResultCipher.from_secret(secret), Decimal(5), 9900)
        job = store.claim("test")
        run = worker.Execution(store, job, settings, SimpleNamespace(resolve=lambda *a, **k: PRICE))
        asyncio.run(run.execute(None, None))
    _, result = domain.detail(owner, row["id"])
    assert result["artifact"]["reviewStatus"] == "DONE"
    assert sizes == [1, 5]
    assert [i["source"] for i in result["artifact"]["images"]] == [
        "USER_BACKGROUND"] * 4
    assert result["artifact"]["provider"] == "pillow"
    assert conn.execute("select count(*) from generation_images").fetchone()[0] == 4
    assert conn.execute("select count(*) from ai_usage_events").fetchone()[0] == 2
    assert domain.quota(owner)["banner"]["used"] == 1
    change = dict(payload, improveFrom=str(row["id"]))
    if use_openai:
        # An unsuccessful correction does not consume the original suggestions.
        aborted, _ = domain.create(owner, "abort-change", change)
        domain.cancel(owner, "cancel-change", aborted["id"], aborted["version"])
        assert domain.quota(owner)["banner"]["used"] == 1
    next_row, _ = domain.create(owner, "improve-key", change)
    assert next_row["id"] != row["id"]
    with pytest.raises(AiError):
        domain.create(owner, "double-click", dict(payload, improveFrom=str(row["id"])))
    assert domain.quota(owner)["banner"]["used"] == 2
    assert domain.detail(owner, row["id"])[1]["suggestions"] == [
        f"Banner {i} · Tăng tương phản giữa chữ và nền để dễ đọc hơn." for i in targets]
    with pool() as db:
        store = worker.JobStore(db, ResultCipher.from_secret(secret), Decimal(5), 9900)
        run = worker.Execution(store, store.claim("test"), settings,
                               SimpleNamespace(resolve=lambda *a, **k: PRICE))
        asyncio.run(run.execute(None, None))
    _, revised = domain.detail(owner, next_row["id"])
    assert batches == []
    assert sizes == [1, 5]  # Editing reuses the original plan and skips a second review.
    assert conn.execute("select count(*) from ai_usage_events").fetchone()[0] == 2
    assert revised["artifact"]["improvedFrom"] == str(row["id"])
    assert not revised["suggestions"] and "reviewStatus" not in revised["artifact"]
    assert not domain.detail(owner, row["id"])[1]["suggestions"]
    for parent in (row, next_row):
        with pytest.raises(AiError):
            domain.create(owner, str(uuid4()), dict(payload, improveFrom=str(parent["id"])))
    assert len(revised["artifact"]["images"]) == 4
    for i, (old, new) in enumerate(zip(result["artifact"]["images"],
                                       revised["artifact"]["images"], strict=True), 1):
        assert old["imageId"] != new["imageId"]
        def read(meta):
            return conn.execute("SELECT data FROM generation_images WHERE id=%s",
                                (meta["imageId"],)).fetchone()[0]
        if i not in targets:
            assert read(old) == read(new)
        else:
            assert old["design"] == new["design"]
            assert read(old) != read(new)
    conn.execute("update banner_backgrounds set expires_at=%s",
                 (datetime.now(UTC)-timedelta(days=1),))
    with pytest.raises(AiError):
        domain.create(owner, "expired-key", payload)
    assert domain.quota(owner)["banner"]["used"] == 2
    purge_backgrounds(conn)
    assert conn.execute("select count(*) from banner_backgrounds").fetchone()[0] == 0
