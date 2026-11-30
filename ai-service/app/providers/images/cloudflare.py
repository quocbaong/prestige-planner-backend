"""Workers AI FLUX adapter."""

from datetime import datetime
from urllib.parse import quote

import httpx
from app.config import Secret
from app.providers.images.base import (
    Image,
    ImageInvalidResponse,
    ImageModelConfig,
    ImageQuotaExhausted,
    ImageResult,
    ImageTransientError,
    ImageUsage,
    collect_images,
    decode_image,
    object_body,
    post,
    transient_status,
)
from app.usage.pricing import BudgetUnavailable

_CENTER_BAND = "main subject in the center band"


class CloudflareImageProvider:
    def __init__(
        self, client: httpx.AsyncClient, *, account_id: str, api_token: Secret, timeout: float = 20,
    ):
        self._client = client
        self._account_id = account_id
        self._api_token = api_token
        self._timeout = timeout

    async def generate_images(
        self, prompt: str, count: int, aspect_ratio: str, deadline: datetime,
        image_model_config: ImageModelConfig,
    ) -> ImageResult:
        neurons = image_model_config.neurons_per_image
        if neurons is None or not neurons.is_finite() or neurons <= 0:
            raise BudgetUnavailable("AI_BUDGET_UNAVAILABLE")
        account = quote(self._account_id, safe="")
        model = quote(image_model_config.model, safe="@/")
        url = f"https://api.cloudflare.com/client/v4/accounts/{account}/ai/run/{model}"

        async def generate_one() -> tuple[Image | None, ImageUsage]:
            response = await post(
                self._client, url, deadline=deadline, timeout=self._timeout,
                headers={"Authorization": f"Bearer {self._api_token.reveal()}"},
                # FLUX.1 schnell returns square images. The model schema has no size fields.
                body={"prompt": f"{prompt}. {_CENTER_BAND}", "steps": 4},
            )
            body = object_body(response) or {}
            errors = body.get("errors")
            codes = [
                error.get("code") for error in errors if isinstance(error, dict)
            ] if isinstance(errors, list) else []
            if 3036 in codes or 5035 in codes:
                raise ImageQuotaExhausted()
            if 3030 in codes:  # FLUX rejects an input flagged as NSFW.
                return None, ImageUsage(images=0)
            if transient_status(response.status_code) or 3007 in codes:
                raise ImageTransientError()
            result = body.get("result")
            if not response.is_success or body.get("success") is not True or not isinstance(
                result, dict,
            ):
                raise ImageInvalidResponse()
            encoded = result.get("image")
            usage = ImageUsage(images=1, neurons=neurons) if encoded else ImageUsage()
            image = decode_image(encoded, "image/jpeg", usage)
            if (image.width, image.height) != (1024, 1024):
                raise ImageInvalidResponse(usage)
            return image, usage

        return await collect_images("cloudflare", count, generate_one)
