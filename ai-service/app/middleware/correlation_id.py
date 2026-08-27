"""Correlation ID propagation without logging request contents or credentials."""

import re
from uuid import uuid4

from starlette.types import ASGIApp, Message, Receive, Scope, Send

from app.observability.logging import correlation_id_context

HEADER_NAME = "x-correlation-id"
MAX_LENGTH = 128
_VALID_ID = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")


def _correlation_id(headers: list[tuple[bytes, bytes]]) -> str:
    incoming = next(
        (
            value.decode("latin-1")
            for name, value in headers
            if name.lower() == HEADER_NAME.encode()
        ),
        "",
    )
    return incoming if _VALID_ID.fullmatch(incoming) else str(uuid4())


class CorrelationIdMiddleware:
    """Add a safe correlation ID to every response and request log context."""

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        correlation_id = _correlation_id(scope.get("headers", []))
        token = correlation_id_context.set(correlation_id)

        async def send_with_correlation(message: Message) -> None:
            if message["type"] == "http.response.start":
                headers = list(message.get("headers", []))
                headers.append((HEADER_NAME.encode(), correlation_id.encode("latin-1")))
                message = {**message, "headers": headers}
            await send(message)

        try:
            await self.app(scope, receive, send_with_correlation)
        finally:
            correlation_id_context.reset(token)
