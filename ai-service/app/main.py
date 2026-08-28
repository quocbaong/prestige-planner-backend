"""FastAPI application factory and Uvicorn entry point for AI service."""

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.api.health import router as health_router
from app.config import Settings
from app.middleware.correlation_id import CorrelationIdMiddleware
from app.observability.logging import configure_logging
from app.observability.metrics import SERVICE_UP

logger = logging.getLogger(__name__)


def create_app(settings: Settings | None = None) -> FastAPI:
    runtime_settings = settings or Settings.from_environment()
    configure_logging(runtime_settings.log_level)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        SERVICE_UP.set(1)
        logger.info(
            "AI Service skeleton started",
            extra={"event": "service_started"},
        )
        try:
            yield
        finally:
            SERVICE_UP.set(0)
            logger.info(
                "AI Service skeleton stopped",
                extra={"event": "service_stopped"},
            )

    application = FastAPI(
        title="AI Service",
        description="AI service operational skeleton; no AI business implementation is public.",
        version="10.0.0-skeleton",
        lifespan=lifespan,
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
    )
    application.add_middleware(CorrelationIdMiddleware)
    application.include_router(health_router)
    return application


app = create_app()


if __name__ == "__main__":
    import uvicorn

    settings = Settings.from_environment()
    uvicorn.run("app.main:app", host="0.0.0.0", port=settings.port, reload=False)
