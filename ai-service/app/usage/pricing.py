"""Versioned USD rates. Token prices are decimal strings per million tokens."""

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
    input: Decimal
    cached_input: Decimal
    output: Decimal
    reasoning: Decimal
    embedding: Decimal

    def cost(self, *, input_tokens=0, output_tokens=0, reasoning_tokens=0,
             cached_input_tokens=0, embedding_tokens=0):
        """Count output and reasoning separately; callers must remove any overlap."""
        values = (input_tokens, output_tokens, reasoning_tokens,
                  cached_input_tokens, embedding_tokens)
        if any(not isinstance(x, int) or isinstance(x, bool) or x < 0 for x in values):
            raise ValueError("token counts must be nonnegative integers")
        if cached_input_tokens > input_tokens:
            raise ValueError("cached input exceeds input")
        return ((input_tokens - cached_input_tokens) * self.input
                + cached_input_tokens * self.cached_input + output_tokens * self.output
                + reasoning_tokens * self.reasoning + embedding_tokens * self.embedding
                ) / Decimal(1000000)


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
                rates = []
                for key in ("input", "cachedInput", "output", "reasoning", "embedding"):
                    raw = row[key]
                    if not isinstance(raw, str):
                        raise ValueError("rates must be strings")
                    value = Decimal(raw)
                    if not value.is_finite() or value < 0:
                        raise ValueError("invalid rate")
                    rates.append(value)
                windows = [(time.fromisoformat(w["start"]), time.fromisoformat(w["end"]))
                           for w in row.get("peakWindows", [])]
                rows.append((row, start, end, windows, Price(data["version"], *rates)))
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
