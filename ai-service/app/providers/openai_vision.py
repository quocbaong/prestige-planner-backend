"""One stateless Responses call with inline previews. No file uploads or SDK retries."""
from base64 import b64encode
from datetime import UTC, datetime

import httpx
from app.providers.base import GenerationResult, Usage
from app.providers.errors import OutputInvalidError, PermanentProviderError


def _tokens(value):
    return value if type(value) is int and value >= 0 else None


def generate(api_key, messages, schema, images, model, deadline, max_tokens):
    content = [{"type": "input_text", "text": messages[1]["content"]}]
    for image in images:
        content.append({
            "type": "input_image", "detail": "high",
            "image_url": "data:image/jpeg;base64," + b64encode(image).decode("ascii"),
        })
    payload = {
        "model": model, "store": False, "reasoning": {"effort": "none"},
        "instructions": messages[0]["content"],
        "input": [{"role": "user", "content": content}],
        "max_output_tokens": max_tokens,
        "text": {"format": {"type": "json_schema", "name": "banner_analysis",
                            "strict": True, "schema": schema}},
    }
    remaining = (deadline - datetime.now(UTC)).total_seconds()
    if remaining <= 0:
        raise PermanentProviderError("AI_TIMEOUT")
    try:
        response = httpx.post(
            "https://api.openai.com/v1/responses", json=payload, timeout=remaining,
            headers={"Authorization": f"Bearer {api_key.reveal()}"}, trust_env=False,
        )
    except httpx.RequestError:
        raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE") from None
    if not response.is_success:
        raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
    try:
        body = response.json()
        raw = body.get("usage") or {}
        cached = _tokens((raw.get("input_tokens_details") or {}).get("cached_tokens"))
        inputs = _tokens(raw.get("input_tokens"))
        usage = Usage(
            inputs, _tokens(raw.get("output_tokens")),
            _tokens((raw.get("output_tokens_details") or {}).get("reasoning_tokens", 0)),
            cached_input_tokens=cached if inputs and cached and cached <= inputs else None,
        )
    except (AttributeError, ValueError):
        raise OutputInvalidError() from None
    if body.get("status") != "completed" or not isinstance(body.get("output"), list):
        raise OutputInvalidError(usage)
    texts = []
    for item in body["output"]:
        if not isinstance(item, dict):
            raise OutputInvalidError(usage)
        if item.get("type") != "message":
            continue
        if not isinstance(item.get("content"), list):
            raise OutputInvalidError(usage)
        for part in item["content"]:
            if not isinstance(part, dict) or part.get("type") != "output_text":
                raise OutputInvalidError(usage, reason="filtered")
            texts.append(part.get("text"))
    if len(texts) != 1 or not isinstance(texts[0], str):
        raise OutputInvalidError(usage)
    return GenerationResult(texts[0], [], "stop", usage)
