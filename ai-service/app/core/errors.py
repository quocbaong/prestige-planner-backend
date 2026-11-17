"""Safe API error responses."""

from app.observability.logging import correlation_id_context
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.types import ASGIApp, Receive, Scope, Send


class AiError(Exception):
    def __init__(
        self, code: str, http_status: int, message: str,
        details: list[dict[str, str]] | None = None, retryable: bool = False,
    ) -> None:
        super().__init__(message)
        self.code = code
        self.http_status = http_status
        self.message = message
        self.details = details or []
        self.retryable = retryable


def error_response(error: AiError) -> JSONResponse:
    return JSONResponse(
        status_code=error.http_status,
        content={
            "code": error.code,
            "message": error.message,
            "correlationId": correlation_id_context.get(),
            "details": error.details,
        },
    )


class UnexpectedErrorMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        started = False

        async def send_checked(message):
            nonlocal started
            if message["type"] == "http.response.start":
                started = True
            await send(message)

        try:
            await self.app(scope, receive, send_checked)
        except Exception:
            if scope["type"] != "http" or started:
                raise
            response = error_response(AiError("AI_INTERNAL_ERROR", 500, "Internal server error"))
            await response(scope, receive, send)


def register_error_handlers(app: FastAPI) -> None:
    @app.exception_handler(AiError)
    async def ai_error_handler(request: Request, exc: AiError) -> JSONResponse:
        return error_response(exc)

    @app.exception_handler(RequestValidationError)
    async def validation_error_handler(
        request: Request, exc: RequestValidationError
    ) -> JSONResponse:
        details = [
            {"field": ".".join(str(part) for part in error["loc"]), "reason": "Invalid value"}
            for error in exc.errors()
        ]
        return error_response(AiError("AI_INPUT_INVALID", 422, "Invalid input", details))
