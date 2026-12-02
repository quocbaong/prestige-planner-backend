"""OpenAI Images adapter: native 16:9 at the low quality tier, which also renders text well."""

import logging
from datetime import datetime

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

URL = "https://api.openai.com/v1/images/generations"
IMAGE_WIDTH = 1536
IMAGE_HEIGHT = 864
QUALITY = "low"
# An exhausted balance or a hard spend limit should hand the batch to Cloudflare.
_BILLING_CODES = ("insufficient_quota", "billing_hard_limit_reached", "credit_balance_exhausted")


def _error_code(body: dict | None) -> str | None:
    error = body.get("error") if body else None
    code = error.get("code") if isinstance(error, dict) else None
    return code if isinstance(code, str) else None


def _tokens(value: object) -> int | None:
    return value if type(value) is int and value >= 0 else None


class OpenAIImageProvider:
    def __init__(self, client: httpx.AsyncClient, *, api_key: Secret, timeout: float = 20):
        self._client = client
        self._api_key = api_key
        self._timeout = timeout

    async def generate_images(
        self, prompt: str | list[str], count: int, aspect_ratio: str, deadline: datetime,
        image_model_config: ImageModelConfig,
    ) -> ImageResult:
        prompts = prompt if isinstance(prompt, list) else [prompt] * count
        if len(prompts) != count:
            raise ImageInvalidResponse()
        indices = iter(range(count))

        async def generate_one() -> tuple[Image | None, ImageUsage]:
            image_prompt = prompts[next(indices)]
            response = await post(
                self._client, URL, deadline=deadline, timeout=self._timeout,
                headers={"Authorization": f"Bearer {self._api_key.reveal()}"},
                body={
                    "model": image_model_config.model, "prompt": image_prompt, "n": 1,
                    "size": f"{IMAGE_WIDTH}x{IMAGE_HEIGHT}", "quality": QUALITY,
                },
            )
            body = object_body(response)
            code = _error_code(body)
            if transient_status(response.status_code) or code in _BILLING_CODES:
                raise ImageTransientError()
            if code == "moderation_blocked":
                logger.info("IMAGE_FILTERED provider=openai reason=moderation_blocked")
                return None, ImageUsage(images=0)
            data = body.get("data") if body and response.is_success else None
            if not isinstance(data, list) or not data or not isinstance(data[0], dict):
                raise ImageInvalidResponse()
            usage_body = body.get("usage") if isinstance(body.get("usage"), dict) else {}
            # The per-image rate in the price table covers the image output tokens.
            usage = ImageUsage(
                images=1, input_tokens=_tokens(usage_body.get("input_tokens")), output_text_tokens=0,
            )
            image = decode_image(data[0].get("b64_json"), "image/png", usage)
            if (image.width, image.height) != (IMAGE_WIDTH, IMAGE_HEIGHT):
                raise ImageInvalidResponse(usage)
            return image, usage

        return await collect_images("openai", count, generate_one)
