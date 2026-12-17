"""Generate Copilot banners for a few sample briefs, for manual grading, without writing product tables.

Runs app.copilot.banner.generate_banner, the function the Copilot worker runs (scene writer, image
prompts, provider selection and safety handling). Quota and budget bookkeeping is stubbed, so
nothing is written to the database; images are saved to --out with a manifest.json.
"""
import argparse
import asyncio
import json
import time
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path
from uuid import uuid4

import httpx

from app.copilot.banner import generate_banner
from app.copilot.schemas import GENERATION_REQUEST
from eval.copilot_run import EvalRegistry, load_copilot_dataset

DEFAULT_IDS = ("DR01", "DR02", "DR03")


class FreePrice:
    neurons_per_image = Decimal(1)

    def cost(self, **_):
        return Decimal(0)

    def image_cost(self, _count):
        return Decimal(0)


class FreePricing:
    def resolve(self, *_, **__):
        return FreePrice()


class EvalExecution:
    """The parts of copilot.worker.Execution that generate_banner uses, minus quota rows."""

    def __init__(self, settings):
        self.settings = settings
        self.pricing = FreePricing()
        self.text_executor = None
        now = datetime.now(UTC)
        self.deadline = now + timedelta(seconds=settings.ai_banner_run_deadline_seconds)
        self.job = {"id": uuid4(), "expires_at": now + timedelta(hours=1)}
        self.retries = 0
        self.scene_calls = 0

    def check_time(self):
        if datetime.now(UTC) >= self.deadline:
            raise TimeoutError("banner deadline")

    def begin(self, amount, *, neurons=None, **_):
        return None, None

    def settle(self, *_, **__):
        return None

    def retry_delay(self, error):
        self.retries += 1
        if self.retries > self.settings.ai_max_transient_retries:
            raise error
        return 2 * self.retries

    def call_scene_text(self, price, amount, invoke, *, deadline):
        self.scene_calls += 1
        return invoke()


async def run(args):
    from app.config import Settings
    from app.prompts.registry import active_from_environment

    dataset, _ = load_copilot_dataset(args.dataset)
    wanted = args.only.split(",") if args.only else list(DEFAULT_IDS)
    items = [i for i in dataset["items"] if i["id"] in wanted]
    settings = Settings.from_environment()
    if settings.ai_daily_cost_limit is None:
        settings = replace(settings, ai_daily_cost_limit=Decimal("1"))
    registry = EvalRegistry(active_from_environment())
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    manifest = {"timestamp": datetime.now(UTC).isoformat(),
                "bannerPrompt": registry.describe("copilot.BANNER"), "items": []}
    async with httpx.AsyncClient() as client:
        for item in items:
            request = GENERATION_REQUEST.validate_python({
                "type": "BANNER", "brief": item["brief"], "locale": item["locale"],
                "timezone": item.get("timezone", "Asia/Ho_Chi_Minh")})
            execution = EvalExecution(settings)
            started = time.monotonic()
            entry = {"id": item["id"], "brief": item["brief"], "images": []}
            try:
                result, images, _ = await generate_banner(execution, request, client,
                                                          registry=registry)
                entry["provider"] = result["artifact"]["provider"]
                entry["warnings"] = result["warnings"]
                entry["sceneWriterUsed"] = execution.scene_calls > 0
                for number, (_, image) in enumerate(images, 1):
                    ext = "png" if image.mime_type == "image/png" else "jpg"
                    name = f"{item['id']}-{number}.{ext}"
                    (out / name).write_bytes(image.data)
                    entry["images"].append({"file": name, "width": image.width,
                                            "height": image.height})
            except Exception as exc:  # noqa: BLE001 - reported per item
                entry["error"] = f"{type(exc).__name__}: {str(exc)[:200]}"
            entry["latencyMs"] = round((time.monotonic() - started) * 1000)
            entry["humanGrade"] = {"onTopic": None, "noGarbledText": None, "usableAsCover": None}
            manifest["items"].append(entry)
            print(f"{item['id']} -> {len(entry['images'])} ảnh "
                  f"{entry.get('provider', entry.get('error'))}", flush=True)
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2),
                                       encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--only", help="comma-separated item ids (default DR01,DR02,DR03)")
    asyncio.run(run(parser.parse_args()))


if __name__ == "__main__":
    main()
