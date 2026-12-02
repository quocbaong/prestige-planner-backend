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

SUPPORTED_MODEL = "@cf/black-forest-labs/flux-2-klein-4b"
IMAGE_WIDTH = 1280
IMAGE_HEIGHT = 720


class CloudflareImageProvider:
    def __init__(
        self, client: httpx.AsyncClient, *, account_id: str, api_token: Secret, timeout: float = 20,
    ):
        self._client = client
        self._account_id = account_id
        self._api_token = api_token
        self._timeout = timeout

    async def generate_images(
        self, prompt: str | list[str], count: int, aspect_ratio: str, deadline: datetime,
        image_model_config: ImageModelConfig,
    ) -> ImageResult:
        neurons = image_model_config.neurons_per_image
        if image_model_config.model != SUPPORTED_MODEL:
            raise BudgetUnavailable("Unsupported Cloudflare image model")
        if neurons is None or not neurons.is_finite() or neurons <= 0:
            raise BudgetUnavailable("AI_BUDGET_UNAVAILABLE")
        account = quote(self._account_id, safe="")
        model = quote(image_model_config.model, safe="@/")
        url = f"https://api.cloudflare.com/client/v4/accounts/{account}/ai/run/{model}"
        prompts = prompt if isinstance(prompt, list) else [prompt] * count
        if len(prompts) != count:
            raise ImageInvalidResponse()
        indices = iter(range(count))

        async def generate_one() -> tuple[Image | None, ImageUsage]:
            image_prompt = prompts[next(indices)]
            response = await post(
                self._client, url, deadline=deadline, timeout=self._timeout,
                headers={"Authorization": f"Bearer {self._api_token.reveal()}"},
                body={"prompt": image_prompt, "width": IMAGE_WIDTH, "height": IMAGE_HEIGHT},
                multipart=True,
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
            if (image.width, image.height) != (IMAGE_WIDTH, IMAGE_HEIGHT):
                raise ImageInvalidResponse(usage)
            return image, usage

        return await collect_images("cloudflare", count, generate_one)
