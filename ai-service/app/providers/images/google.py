"""Gemini generateContent adapter for image-only output."""

import logging
from datetime import datetime
from urllib.parse import quote

import httpx
from app.config import Secret
from app.providers.images.base import (
    Image,
    ImageInvalidResponse,
    ImageModelConfig,
    ImageResult,
    ImageTransientError,
    ImageUsage,
    collect_images,
    decode_image,
    object_body,
    post,
    transient_status,
)

logger = logging.getLogger(__name__)

_FINISH_REASONS = (
    "STOP", "MAX_TOKENS", "SAFETY", "RECITATION", "LANGUAGE", "OTHER", "BLOCKLIST",
    "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "IMAGE_PROHIBITED_CONTENT",
    "IMAGE_OTHER", "NO_IMAGE", "IMAGE_RECITATION",
)
_BLOCK_REASONS = ("SAFETY", "OTHER", "BLOCKLIST", "PROHIBITED_CONTENT", "IMAGE_SAFETY")


def _mapping(value: object) -> dict:
    return value if isinstance(value, dict) else {}


def _tokens(value: object) -> int | None:
    return value if type(value) is int and value >= 0 else None


def _billing_error(body: dict, status: int) -> bool:
    error = _mapping(body.get("error"))
    message = error.get("message")
    if not isinstance(message, str):
        return False
    message = message.lower()
    return (
        status == 400 and error.get("status") == "FAILED_PRECONDITION" and "billing" in message
        or status == 403 and error.get("status") == "PERMISSION_DENIED"
        and ("outstanding balance" in message or "billing is disabled" in message)
    )


def _read_image(body: dict) -> tuple[Image | None, ImageUsage]:
    candidates = body.get("candidates", [])
    if not isinstance(candidates, list) or (candidates and not isinstance(candidates[0], dict)):
        raise ImageInvalidResponse()
    candidate = candidates[0] if candidates else {}
    parts = _mapping(candidate.get("content")).get("parts", [])
    if not isinstance(parts, list) or any(not isinstance(part, dict) for part in parts):
        raise ImageInvalidResponse()
    inline = next((part for part in parts if "inlineData" in part), None)
    metadata = _mapping(body.get("usageMetadata"))
    input_tokens = _tokens(metadata.get("promptTokenCount"))
    details = metadata.get("candidatesTokensDetails")
    text_tokens = None
    if isinstance(details, list):
        counts = [
            _tokens(detail.get("tokenCount")) for detail in details
            if isinstance(detail, dict) and detail.get("modality") == "TEXT"
        ]
        if all(value is not None for value in counts):
            text_tokens = sum(counts)
    thoughts = _tokens(metadata.get("thoughtsTokenCount"))
    if text_tokens is not None:
        text_tokens += thoughts or 0
    usage = ImageUsage(
        images=int(inline is not None), input_tokens=input_tokens, output_text_tokens=text_tokens,
    )
    if inline is not None:
        data = _mapping(inline["inlineData"])
        return decode_image(data.get("data"), data.get("mimeType"), usage), usage

    finish = candidate.get("finishReason")
    block = _mapping(body.get("promptFeedback")).get("blockReason")
    logger.info(
        "IMAGE_FILTERED provider=google finish_reason=%s block_reason=%s",
        finish if finish in _FINISH_REASONS else "UNREPORTED",
        block if block in _BLOCK_REASONS else "UNREPORTED",
    )
    return None, usage


class GoogleImageProvider:
    def __init__(self, client: httpx.AsyncClient, *, api_key: Secret, timeout: float = 20):
        self._client = client
        self._api_key = api_key
        self._timeout = timeout

    async def generate_images(
        self, prompt: str, count: int, aspect_ratio: str, deadline: datetime,
        image_model_config: ImageModelConfig,
    ) -> ImageResult:
        model = quote(image_model_config.model, safe="")
        url = f"https://generativelanguage.googleapis.com/v1/models/{model}:generateContent"

        async def generate_one() -> tuple[Image | None, ImageUsage]:
            response = await post(
                self._client, url, deadline=deadline, timeout=self._timeout,
                headers={"x-goog-api-key": self._api_key.reveal()},
                body={
                    "contents": [{"parts": [{"text": prompt}]}],
                    "generationConfig": {
                        "responseModalities": ["IMAGE"],
                        "imageConfig": {"aspectRatio": aspect_ratio, "imageSize": "1K"},
                    },
                },
            )
            if transient_status(response.status_code):
                raise ImageTransientError()
            body = object_body(response)
            if body is not None and _billing_error(body, response.status_code):
                raise ImageTransientError()
            if not response.is_success or body is None or "error" in body:
                raise ImageInvalidResponse()
            return _read_image(body)

        return await collect_images("google", count, generate_one)
