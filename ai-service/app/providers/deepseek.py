"""DeepSeek Chat Completions HTTP adapter.

NOT_VERIFIED: DeepSeek embedding availability; this adapter does not support it.
NOT_VERIFIED: project-specific model availability, tool/JSON quality and latency.
Thinking-mode tool loops require reasoning_content to remain in memory and be
returned in subsequent assistant messages. Callers must never persist or log it.
"""

import json
import math
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from typing import Any
from urllib.parse import urlsplit

import httpx
from app.config import Secret
from app.providers.base import GenerationBudget, GenerationResult, ModelConfig, Usage
from app.providers.errors import (
    NotSupported,
    OutputInvalidError,
    PermanentProviderError,
    TransientProviderError,
)


def _retry_after(value: str | None) -> float | None:
    if not value:
        return None
    try:
        seconds = float(value)
        return max(0.0, seconds) if math.isfinite(seconds) else None
    except ValueError:
        try:
            date = parsedate_to_datetime(value)
            return max(0.0, (date - datetime.now(UTC)).total_seconds())
        except (TypeError, ValueError, OverflowError):
            return None


def _token_count(value: Any) -> int | None:
    return value if type(value) is int and value >= 0 else None


def _usage(data: dict) -> Usage:
    """Usage as reported; any missing or malformed count stays None (never a guessed 0)."""
    reported = data.get("usage")
    reported = reported if isinstance(reported, dict) else {}
    details = reported.get("completion_tokens_details")
    details = details if isinstance(details, dict) else {}
    output_tokens = _token_count(reported.get("completion_tokens"))
    reasoning_tokens = _token_count(details.get("reasoning_tokens"))
    if "reasoning_tokens" not in details and output_tokens is not None:
        reasoning_tokens = 0  # non-thinking call: the field is omitted, zero is what was billed
    return Usage(
        input_tokens=_token_count(reported.get("prompt_tokens")),
        cached_input_tokens=_token_count(reported.get("prompt_cache_hit_tokens")),
        output_tokens=output_tokens,
        reasoning_tokens=reasoning_tokens,
        provider_request_ref=data.get("id") if isinstance(data.get("id"), str) else None,
    )


class DeepSeekProvider:
    def __init__(
        self, *, base_url: str, api_key: Secret, timeout: float = 20,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        try:
            url = urlsplit(base_url)
            valid = (url.scheme == "https" and url.hostname == "api.deepseek.com"
                     and url.port in (None, 443) and not url.username and not url.password
                     and not url.query and not url.fragment and url.path.rstrip("/") in ("", "/v1"))
        except ValueError:
            valid = False
        if not valid or not api_key.reveal() or not math.isfinite(timeout) or timeout <= 0:
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
        self._url = base_url.rstrip("/") + "/chat/completions"
        self._api_key = api_key
        self._timeout = min(timeout, 20.0)
        self._transport = transport

    def generate(
        self, messages: list[dict[str, Any]], tools: list[dict[str, Any]] | None,
        output_schema: dict[str, Any] | None, deadline: datetime,
        budget: GenerationBudget, model_config: ModelConfig,
    ) -> GenerationResult:
        remaining = (deadline - datetime.now(UTC)).total_seconds()
        if remaining <= 0:
            raise TransientProviderError("AI_TIMEOUT")
        payload: dict[str, Any] = {
            "model": model_config.model, "messages": messages,
            "max_tokens": budget.max_output_tokens,
            "thinking": {"type": "enabled" if model_config.thinking else "disabled"},
            "stream": False,
        }
        if tools:
            payload["tools"] = tools
        if output_schema is not None:
            payload["response_format"] = {"type": "json_object"}
        try:
            with httpx.Client(
                transport=self._transport, follow_redirects=False, trust_env=False
            ) as client:
                response = client.post(
                    self._url, headers={"Authorization": "Bearer " + self._api_key.reveal()},
                    json=payload, timeout=min(self._timeout, remaining),
                )
        except httpx.TimeoutException:
            raise TransientProviderError("AI_TIMEOUT") from None
        except httpx.RequestError:
            raise TransientProviderError("AI_PROVIDER_UNAVAILABLE") from None
        if response.status_code == 429 or response.status_code >= 500:
            raise TransientProviderError(
                "AI_PROVIDER_UNAVAILABLE",
                retry_after=_retry_after(response.headers.get("Retry-After")),
            )
        if response.status_code != 200:
            code = (
                "AI_PROVIDER_UNAVAILABLE" if response.status_code in (401, 403)
                else "AI_OUTPUT_INVALID"
            )
            raise PermanentProviderError(code)
        try:
            data = response.json()
            if not isinstance(data, dict):
                raise ValueError
        except ValueError:
            raise OutputInvalidError() from None
        usage = _usage(data)  # read before validating: an unusable answer is still billed
        try:
            choice = data["choices"][0]
            message = choice["message"]
            content = message.get("content")
            calls = message.get("tool_calls") or []
            finish = choice["finish_reason"]
            if not isinstance(finish, str) or not isinstance(calls, list):
                raise ValueError
            if finish == "length":
                raise OutputInvalidError(usage, reason="token_limit")
            if finish == "content_filter":
                raise OutputInvalidError(usage, reason="filtered")
            if content is not None and not isinstance(content, str):
                raise ValueError
            if not (content and content.strip()) and not calls:
                raise ValueError
            if output_schema is not None and not calls:
                if not isinstance(json.loads(content), dict):
                    raise OutputInvalidError(usage, reason="invalid_schema")
            reasoning = message.get("reasoning_content")
            if reasoning is not None and not isinstance(reasoning, str):
                raise ValueError
            return GenerationResult(content, calls, finish, usage, reasoning)
        except json.JSONDecodeError:
            raise OutputInvalidError(usage, reason="invalid_json") from None
        except (ValueError, TypeError, KeyError, IndexError, AttributeError):
            raise OutputInvalidError(usage) from None

    def embed(self, texts: list[str], embedding_config: Any) -> None:
        raise NotSupported()
