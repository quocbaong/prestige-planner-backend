"""Gemini REST adapter.

NOT_VERIFIED: account-specific model availability, the complete set of allowed
embedding dimensions, and project-specific tool/JSON quality and latency.
Gemini thought signatures are carried in reasoning_content for the next turn;
callers must keep it in memory and never persist or log it.
The boolean thinking setting selects HIGH or LOW; LOW does not turn thinking off.
"""

import json
import math
import re
from datetime import UTC, datetime
from typing import Any
from urllib.parse import urlsplit

import httpx
from app.config import Secret
from app.providers.base import (
    EmbeddingResult,
    GenerationBudget,
    GenerationResult,
    ModelConfig,
    Usage,
)
from app.providers.deepseek import _retry_after, _token_count
from app.providers.errors import (
    OutputInvalidError,
    PermanentProviderError,
    TransientProviderError,
)


def _usage(data: dict) -> Usage:
    """Usage as reported. output_tokens includes thinking tokens (same convention as DeepSeek's
    completion_tokens); a missing or malformed count stays None, never a guessed 0."""
    reported = data.get("usageMetadata")
    reported = reported if isinstance(reported, dict) else {}
    output_tokens = _token_count(reported.get("candidatesTokenCount"))
    reasoning_tokens = _token_count(reported.get("thoughtsTokenCount"))
    if "thoughtsTokenCount" not in reported and output_tokens is not None:
        reasoning_tokens = 0  # no thinking happened: zero is reported, not guessed
    if output_tokens is not None and reasoning_tokens is not None:
        output_tokens += reasoning_tokens
    return Usage(
        input_tokens=_token_count(reported.get("promptTokenCount")),
        output_tokens=output_tokens,
        reasoning_tokens=reasoning_tokens,
        provider_request_ref=data.get("responseId")
        if isinstance(data.get("responseId"), str)
        else None,
    )


class GeminiProvider:
    def __init__(
        self,
        *,
        base_url: str,
        api_key: Secret,
        timeout: float = 20,
        transport: httpx.BaseTransport | None = None,
        embedding_model: str | None = None,
        embedding_dimensions: int | None = None,
    ) -> None:
        try:
            url = urlsplit(base_url)
            valid = (
                url.scheme == "https"
                and url.hostname == "generativelanguage.googleapis.com"
                and url.port in (None, 443)
                and not url.username
                and not url.password
                and not url.query
                and not url.fragment
                and url.path.rstrip("/") in ("", "/v1beta")
            )
        except ValueError:
            valid = False
        if not valid or not api_key.reveal().strip() or not math.isfinite(timeout) or timeout <= 0:
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
        self._base = base_url.rstrip("/")
        if not self._base.endswith("/v1beta"):
            self._base += "/v1beta"
        self._key = api_key
        self._timeout = min(timeout, 20.0)
        self._transport = transport
        self._embedding_model = embedding_model
        self._embedding_dimensions = embedding_dimensions

    def _post(self, model: str, method: str, payload: dict, timeout: float) -> dict:
        if not isinstance(model, str) or not re.fullmatch(r"[A-Za-z0-9._-]+", model):
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
        try:
            with httpx.Client(
                transport=self._transport, follow_redirects=False, trust_env=False
            ) as client:
                response = client.post(
                    f"{self._base}/models/{model}:{method}",
                    headers={"x-goog-api-key": self._key.reveal()},
                    json=payload,
                    timeout=timeout,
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
            raise PermanentProviderError(
                "AI_PROVIDER_UNAVAILABLE"
                if response.status_code in (401, 403)
                else "AI_OUTPUT_INVALID"
            )
        try:
            data = response.json()
            if not isinstance(data, dict):
                raise ValueError
            return data
        except (ValueError, TypeError):
            raise OutputInvalidError() from None

    def generate(
        self,
        messages: list[dict[str, Any]],
        tools: list[dict[str, Any]] | None,
        output_schema: dict[str, Any] | None,
        deadline: datetime,
        budget: GenerationBudget,
        model_config: ModelConfig,
        *, images: tuple[bytes, ...] = (),
    ) -> GenerationResult:
        remaining = (deadline - datetime.now(UTC)).total_seconds()
        if remaining <= 0:
            raise TransientProviderError("AI_TIMEOUT")
        try:
            contents = []
            system = []
            calls_by_id = {}
            for message in messages:
                role, content = message["role"], message.get("content")
                if role == "system" and isinstance(content, str):
                    system.append({"text": content})
                elif role == "assistant" and message.get("tool_calls"):
                    calls = message["tool_calls"]
                    for call in calls:
                        calls_by_id[call["id"]] = call["function"]["name"]
                    continuation = message.get("reasoning_content")
                    if continuation:
                        parts = json.loads(continuation)
                        if not isinstance(parts, list):
                            raise ValueError
                    else:
                        parts = ([{"text": content}] if content else [])
                        for call in calls:
                            args = json.loads(call["function"]["arguments"])
                            if not isinstance(args, dict):
                                raise ValueError
                            parts.append({"functionCall": {
                                "name": call["function"]["name"], "args": args,
                                "id": call["id"],
                            }})
                    contents.append({"role": "model", "parts": parts})
                elif role == "tool" and isinstance(content, str):
                    call_id = message["tool_call_id"]
                    name = calls_by_id[call_id]
                    try:
                        result = json.loads(content)
                    except ValueError:
                        result = content
                    response = result if isinstance(result, dict) else {"result": result}
                    contents.append({"role": "user", "parts": [{"functionResponse": {
                        "name": name, "id": call_id, "response": response,
                    }}]})
                elif role in ("user", "assistant") and isinstance(content, str):
                    contents.append(
                        {
                            "role": "model" if role == "assistant" else "user",
                            "parts": [{"text": content}],
                        }
                    )
                else:
                    raise ValueError
            if images:
                from base64 import b64encode
                if not contents or contents[-1]["role"] != "user" or len(images) > 5:
                    raise ValueError
                contents[-1]["parts"].extend(
                    {"inlineData": {"mimeType": "image/jpeg", "data": b64encode(img).decode()}}
                    for img in images
                )
            generation: dict[str, Any] = {
                "maxOutputTokens": budget.max_output_tokens,
                "thinkingConfig": {"thinkingLevel": "HIGH" if model_config.thinking else "LOW"},
            }
            if output_schema is not None:
                generation.update(
                    responseMimeType="application/json", responseJsonSchema=output_schema
                )
            payload: dict[str, Any] = {"contents": contents, "generationConfig": generation}
            if system:
                payload["systemInstruction"] = {"parts": system}
            if tools:
                payload["tools"] = [{"functionDeclarations": [tool["function"] for tool in tools]}]
        except (KeyError, TypeError, ValueError):
            raise PermanentProviderError("AI_OUTPUT_INVALID") from None
        data = self._post(
            model_config.model, "generateContent", payload, min(self._timeout, remaining)
        )
        usage = _usage(data)  # read before validating: an unusable answer is still billed
        try:
            candidate = data["candidates"][0]
            if candidate["finishReason"] == "MAX_TOKENS":
                raise OutputInvalidError(usage, reason="token_limit")
            if candidate["finishReason"] != "STOP":
                raise OutputInvalidError(usage, reason="filtered")
            parts = candidate["content"]["parts"]
            text_parts, calls = [], []
            for part in parts:
                if "text" in part and not part.get("thought"):
                    if not isinstance(part["text"], str):
                        raise ValueError
                    text_parts.append(part["text"])
                elif "functionCall" in part:
                    call = part["functionCall"]
                    if not isinstance(call["name"], str) or not isinstance(
                        call.get("args", {}), dict
                    ):
                        raise ValueError
                    calls.append(
                        {
                            "id": call.get("id", call["name"]),
                            "type": "function",
                            "function": {
                                "name": call["name"],
                                "arguments": json.dumps(call.get("args", {})),
                            },
                        }
                    )
                elif not part.get("thought"):
                    raise ValueError
            content = "".join(text_parts) or None
            if not (content and content.strip()) and not calls:
                raise ValueError
            if (
                output_schema is not None
                and not calls
                and not isinstance(json.loads(content), dict)
            ):
                raise OutputInvalidError(usage, reason="invalid_schema")
            continuation = json.dumps(parts) if calls else None
            return GenerationResult(
                content, calls, "tool_calls" if calls else "stop", usage, continuation
            )
        except json.JSONDecodeError:
            raise OutputInvalidError(usage, reason="invalid_json") from None
        except (ValueError, TypeError, KeyError, IndexError, AttributeError):
            raise OutputInvalidError(usage) from None

    def embed(self, texts: list[str], embedding_config: Any = None) -> EmbeddingResult:
        try:
            if embedding_config is None:
                model, dimensions = self._embedding_model, self._embedding_dimensions
            elif hasattr(embedding_config, "gemini_embedding_model"):
                model = embedding_config.gemini_embedding_model
                dimensions = embedding_config.embedding_dimensions
            else:
                model, dimensions = embedding_config.model, embedding_config.dimensions
            version = model
            if (
                not isinstance(model, str)
                or not model
                or type(dimensions) is not int
                or dimensions <= 0
                or not isinstance(version, str)
                or not version
                or not texts
                or any(not isinstance(text, str) for text in texts)
            ):
                raise ValueError
        except (AttributeError, ValueError, TypeError):
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE") from None
        vectors = []
        for text in texts:
            data = self._post(
                model,
                "embedContent",
                {"content": {"parts": [{"text": text}]}, "outputDimensionality": dimensions},
                self._timeout,
            )
            try:
                values = data["embedding"]["values"]
                if (
                    not isinstance(values, list)
                    or len(values) != dimensions
                    or any(type(x) not in (int, float) or not math.isfinite(x) for x in values)
                ):
                    raise ValueError
                vectors.append([float(x) for x in values])
            except (KeyError, TypeError, ValueError, OverflowError):
                raise PermanentProviderError("AI_OUTPUT_INVALID") from None
        return EmbeddingResult(vectors, model, dimensions, version, Usage())

