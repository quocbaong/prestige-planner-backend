"""Image provider contract and shared, safe HTTP handling."""

import asyncio
from base64 import b64decode
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from datetime import UTC, datetime
from decimal import Decimal
from typing import Literal, Protocol

import httpx
from app.providers.errors import ProviderError

ProviderName = Literal["cloudflare", "openai"]


@dataclass(frozen=True, slots=True)
class ImageModelConfig:
    model: str
    neurons_per_image: Decimal | None = None


@dataclass(frozen=True, slots=True)
class Image:
    data: bytes = field(repr=False)
    mime_type: str
    width: int
    height: int


@dataclass(frozen=True, slots=True)
class ImageUsage:
    # One report per request, None for a quantity the provider did not report.
    images: int | None = None
    input_tokens: int | None = None
    output_text_tokens: int | None = None
    neurons: Decimal | None = None


@dataclass(frozen=True, slots=True)
class ImageResult:
    images: list[Image]
    filtered_count: int
    provider: ProviderName
    usage_units: tuple[ImageUsage, ...]


class ImageProvider(Protocol):
    async def generate_images(
        self, prompt: str, count: int, aspect_ratio: str, deadline: datetime,
        image_model_config: ImageModelConfig,
    ) -> ImageResult: ...


class ImageError(ProviderError):
    def __init__(self, code: str, *, retryable: bool, usage: ImageUsage | None = None):
        super().__init__(code, retryable=retryable)
        self.usage_units = (usage if usage is not None else ImageUsage(),)


class ImageQuotaExhausted(ImageError):
    def __init__(self):
        super().__init__("AI_QUOTA_EXCEEDED", retryable=True)


class ImageTransientError(ImageError):
    def __init__(self):
        super().__init__("AI_PROVIDER_UNAVAILABLE", retryable=True)


class ImageSafetyBlocked(ImageError):
    def __init__(self):
        super().__init__("SAFETY_FILTERED", retryable=True)


class ImageInvalidResponse(ImageError):
    def __init__(self, usage: ImageUsage | None = None):
        super().__init__("AI_OUTPUT_INVALID", retryable=False, usage=usage)


async def post(
    client: httpx.AsyncClient, url: str, *, deadline: datetime, timeout: float,
    headers: dict[str, str], body: dict, multipart: bool = False,
) -> httpx.Response:
    # A cold FLUX model can take about a minute on its first call, so no fixed 20 s cap here.
    remaining = min(timeout, (deadline - datetime.now(UTC)).total_seconds())
    if remaining <= 0:
        raise ImageTransientError()
    try:
        async with asyncio.timeout(remaining):
            return await client.post(
                url, headers=headers,
                files={key: (None, str(value)) for key, value in body.items()} if multipart else None,
                json=None if multipart else body, timeout=remaining, follow_redirects=False,
            )
    except (TimeoutError, httpx.RequestError):
        raise ImageTransientError() from None


def object_body(response: httpx.Response) -> dict | None:
    try:
        body = response.json()
    except ValueError:
        return None
    return body if isinstance(body, dict) else None


def transient_status(status: int) -> bool:
    return status in (402, 408, 429) or 500 <= status < 600


async def collect_images(
    provider: ProviderName, count: int, generate_one: Callable[[], Awaitable[tuple[
        Image | None, ImageUsage,
    ]]],
) -> ImageResult:
    if type(count) is not int or not 1 <= count <= 4:
        raise ValueError("AI_INPUT_INVALID")
    # Await all requests so the accounting caller sees completed siblings, even on failure.
    results = await asyncio.gather(*(generate_one() for _ in range(count)), return_exceptions=True)
    images = []
    usage = []
    errors = []
    filtered = 0
    for result in results:
        if isinstance(result, BaseException):
            if not isinstance(result, ImageError):
                raise result
            errors.append(result)
            usage.extend(result.usage_units)
            continue
        image, report = result
        usage.append(report)
        if image is None:
            filtered += 1
        else:
            images.append(image)
    for error_type in (ImageQuotaExhausted, ImageInvalidResponse, ImageTransientError):
        for error in errors:
            if isinstance(error, error_type):
                error.usage_units = tuple(usage)
                raise error
    return ImageResult(images, filtered, provider, tuple(usage))


def decode_image(encoded: object, mime_type: object, usage: ImageUsage) -> Image:
    if not isinstance(encoded, str):
        raise ImageInvalidResponse(usage)
    try:
        data = b64decode(encoded, validate=True)
    except ValueError:
        raise ImageInvalidResponse(usage) from None
    if mime_type == "image/png" and (
        len(data) >= 33 and data.startswith(b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR")
    ):
        width = int.from_bytes(data[16:20], "big")
        height = int.from_bytes(data[20:24], "big")
    elif mime_type == "image/jpeg":
        width, height = _jpeg_dimensions(data)
    else:
        raise ImageInvalidResponse(usage)
    if not width or not height:
        raise ImageInvalidResponse(usage)
    return Image(data, mime_type, width, height)


def _jpeg_dimensions(data: bytes) -> tuple[int, int]:
    if not data.startswith(b"\xff\xd8"):
        return 0, 0
    offset = 2
    while offset < len(data) and data[offset] == 0xFF:
        while offset < len(data) and data[offset] == 0xFF:
            offset += 1
        if offset + 2 >= len(data):
            break
        marker = data[offset]
        size = int.from_bytes(data[offset + 1:offset + 3], "big")
        if size < 2 or offset + 1 + size > len(data) or marker in (0xDA, 0xD9):
            break
        # Start-of-frame markers carry the image dimensions.
        if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC) and size >= 8:
            height = int.from_bytes(data[offset + 4:offset + 6], "big")
            width = int.from_bytes(data[offset + 6:offset + 8], "big")
            return width, height
        offset += 1 + size
    return 0, 0
