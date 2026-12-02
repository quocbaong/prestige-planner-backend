import json
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path

import pytest
from app.config import Settings
from app.usage.pricing import BudgetUnavailable, Pricing

VALID_FROM = datetime(2026, 12, 2, tzinfo=UTC)
CF_MODEL = "@cf/black-forest-labs/flux-2-klein-4b"
PRICING_PATH = Path(__file__).resolve().parents[2] / "config" / "pricing.example.json"


def test_image_rates_and_token_charges():
    pricing = Pricing.load(PRICING_PATH)
    openai_model = Settings().ai_image_openai_model
    openai = pricing.resolve("openai", openai_model, VALID_FROM, conservative=True)
    # gpt-image-2 low 1536x864 measured 120 output tokens ($0.0036) live; $0.005 covers it.
    assert openai.image_cost(4) + openai.cost(input_tokens=400) == Decimal("0.022")
    assert openai.image_cost(2) + openai.cost(input_tokens=400, output_tokens=100) == Decimal(
        "0.015"
    )
    cloudflare = pricing.resolve("cloudflare", CF_MODEL, VALID_FROM)
    assert cloudflare.image_cost(4) == 0
    assert cloudflare.neurons_per_image == Decimal("156.3")
    legacy = pricing.resolve("cloudflare", "@cf/black-forest-labs/flux-1-schnell", VALID_FROM)
    assert legacy.neurons_per_image == Decimal("57.6")
    with pytest.raises(BudgetUnavailable, match="no price for reported token usage"):
        cloudflare.cost(input_tokens=1)
    with pytest.raises(BudgetUnavailable):
        pricing.resolve("openai", "unknown", VALID_FROM)
    with pytest.raises(BudgetUnavailable):
        pricing.resolve("openai", openai_model, datetime(2026, 12, 2, tzinfo=UTC)
                        - timedelta(microseconds=1))
    with pytest.raises(BudgetUnavailable, match="no image price"):
        pricing.resolve("gemini", "gemini-embedding-001", VALID_FROM).image_cost(1)
    with pytest.raises(ValueError):
        openai.image_cost(True)


@pytest.mark.parametrize(
    "row",
    [
        {"image": 1},
        {"image": "Infinity"},
        {"image": "-1"},
        {"image": "0", "neuronsPerImage": None},
        {"image": "0", "input": "NaN"},
        {"neuronsPerImage": "57.6"},
        {"input": "0", "output": "0", "reasoning": "0", "embedding": "0"},
    ],
)
def test_invalid_image_or_incomplete_text_rate_fails_closed(monkeypatch, row):
    rate = {"provider": "example", "model": "example", "validFrom": "2026-11-29", **row}
    config = json.dumps({"currency": "USD", "version": "test", "rates": [rate]})
    monkeypatch.setattr(Path, "read_text", lambda self, *, encoding: config)
    with pytest.raises(BudgetUnavailable):
        Pricing.load(PRICING_PATH)


def test_ambiguous_image_rates_fail_closed(monkeypatch):
    row = {"provider": "openai", "model": "image", "validFrom": "2026-11-29", "image": "1"}
    config = json.dumps({"currency": "USD", "version": "test", "rates": [row, row]})
    monkeypatch.setattr(Path, "read_text", lambda self, *, encoding: config)
    with pytest.raises(BudgetUnavailable, match="unambiguous"):
        Pricing.load(PRICING_PATH).resolve("openai", "image", VALID_FROM)
