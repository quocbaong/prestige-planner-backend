"""Versioned USD rates per million tokens or per image."""

import json
import os
from dataclasses import dataclass
from datetime import UTC, datetime, time
from decimal import Decimal, InvalidOperation
from pathlib import Path


class BudgetUnavailable(Exception):
    code = "AI_BUDGET_UNAVAILABLE"


@dataclass(frozen=True)
class Price:
    version: str
    input: Decimal | None
    cached_input: Decimal | None
    output: Decimal | None
    reasoning: Decimal | None
    embedding: Decimal | None
    image: Decimal | None = None
    neurons_per_image: Decimal | None = None

    def cost(self, *, input_tokens=0, output_tokens=0, reasoning_tokens=0,
             cached_input_tokens=0, embedding_tokens=0):
        """Count output and reasoning separately; callers must remove any overlap."""
        values = (input_tokens, output_tokens, reasoning_tokens,
                  cached_input_tokens, embedding_tokens)
        if any(not isinstance(x, int) or isinstance(x, bool) or x < 0 for x in values):
            raise ValueError("token counts must be nonnegative integers")
        if cached_input_tokens > input_tokens:
            raise ValueError("cached input exceeds input")
        total = Decimal(0)
        for count, rate in zip(
            (input_tokens - cached_input_tokens, cached_input_tokens, output_tokens,
             reasoning_tokens, embedding_tokens),
            (self.input, self.cached_input, self.output, self.reasoning, self.embedding),
            strict=True,
        ):
            if count:
                if rate is None:
                    raise BudgetUnavailable("no price for reported token usage")
                total += count * rate
        return total / Decimal(1000000)

    def image_cost(self, count: int) -> Decimal:
        if type(count) is not int or count < 0:
            raise ValueError("image count must be a nonnegative integer")
        if self.image is None:
            raise BudgetUnavailable("no image price for call")
        return count * self.image


def _rate(raw: object) -> Decimal:
    if not isinstance(raw, str):
        raise ValueError("rates must be strings")
    value = Decimal(raw)
    if not value.is_finite() or value < 0:
        raise ValueError("invalid rate")
    return value


class Pricing:
    def __init__(self, rows):
        self.rows = rows

    @classmethod
    def load(cls, path=None):
        try:
            path = path or os.environ["AI_PRICING_CONFIG"]
            data = json.loads(Path(path).read_text(encoding="utf-8"))
            if data["currency"] != "USD" or not data["version"] or not data["rates"]:
                raise ValueError("invalid pricing config")
            rows = []
            for row in data["rates"]:
                if not row["provider"] or not row["model"]:
                    raise ValueError("missing provider or model")
                start = datetime.fromisoformat(row["validFrom"]).replace(tzinfo=UTC)
                end = (datetime.fromisoformat(row["validTo"]).replace(tzinfo=UTC)
                       if row.get("validTo") else None)
                is_image = "image" in row
                if not is_image and "neuronsPerImage" in row:
                    raise ValueError("neuron rate requires an image price")
                rates = [
                    _rate(row[key]) if key in row or not is_image else None
                    for key in ("input", "cachedInput", "output", "reasoning", "embedding")
                ]
                image = _rate(row["image"]) if is_image else None
                neurons = _rate(row["neuronsPerImage"]) if "neuronsPerImage" in row else None
                windows = [(time.fromisoformat(w["start"]), time.fromisoformat(w["end"]))
                           for w in row.get("peakWindows", [])]
                price = Price(data["version"], *rates, image=image, neurons_per_image=neurons)
                rows.append((row, start, end, windows, price))
            return cls(rows)
        except (OSError, KeyError, ValueError, TypeError, InvalidOperation) as exc:
            raise BudgetUnavailable("pricing configuration unavailable") from exc

    def resolve(self, provider, model, at, *, conservative=False):
        if at.tzinfo is None:
            raise ValueError("call time must be timezone aware")
        at = at.astimezone(UTC)
        matches = []
        for row, start, end, windows, price in self.rows:
            if row["provider"] != provider or row["model"] != model:
                continue
            if at < start or (end and at.date() > end.date()):
                continue
            peak = at.weekday() < 5 and any(
                a <= at.time().replace(tzinfo=None) < b for a, b in windows
            )
            if windows and not conservative and (row.get("period") == "peak") != peak:
                continue
            if windows and conservative and row.get("period") != "peak":
                continue
            matches.append(price)
        if len(matches) != 1:
            raise BudgetUnavailable("no unambiguous price for call")
        return matches[0]
