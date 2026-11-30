"""FastAPI application factory and Uvicorn entry point for AI service."""

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.api.admin_settings import router as admin_settings_router
from app.api.health import router as health_router
from app.api.internal_content_access import router as content_access_router
from app.api.internal_quota import router as internal_quota_router
from app.api.internal_runs import router as internal_runs_router
from app.api.public_capabilities import router as capabilities_router
from app.api.public_citations import router as citations_router
from app.api.public_feedback import router as feedback_router
from app.api.public_generations import router as generations_router
from app.api.public_knowledge import router as knowledge_router
from app.api.public_usage import router as usage_router
from app.config import Settings
from app.core.errors import UnexpectedErrorMiddleware, register_error_handlers
from app.middleware.correlation_id import CorrelationIdMiddleware
from app.observability.logging import configure_logging
from app.observability.metrics import SERVICE_UP
from app.persistence.db import create_pool
from app.prompts.registry import (
    PROMPTS_DIR,
    PostgresPromptRepository,
    PromptRegistry,
    active_from_environment,
)

logger = logging.getLogger(__name__)


def create_app(settings: Settings | None = None) -> FastAPI:
    runtime_settings = settings or Settings.from_environment()
    configure_logging(runtime_settings.log_level, runtime_settings.ai_log_redaction_enabled)

    @asynccontextmanager
    async def lifespan(application: FastAPI):
        if runtime_settings.ai_enabled or any(
            (runtime_settings.ai_db_host, runtime_settings.ai_db_name, runtime_settings.ai_db_user)
        ):
            with create_pool(runtime_settings) as pool:
                application.state.prompt_registry = PromptRegistry(
                    PostgresPromptRepository(pool), PROMPTS_DIR, active_from_environment()
                )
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
    application.state.settings = runtime_settings
    register_error_handlers(application)
    application.add_middleware(UnexpectedErrorMiddleware)
    application.add_middleware(CorrelationIdMiddleware)
    application.include_router(health_router)
    application.include_router(internal_runs_router)
    application.include_router(internal_quota_router)
    application.include_router(content_access_router)
    application.include_router(citations_router)
    application.include_router(feedback_router)
    application.include_router(generations_router)
    application.include_router(capabilities_router)
    application.include_router(usage_router)
    application.include_router(knowledge_router)
    application.include_router(admin_settings_router)
    return application


app = create_app()


if __name__ == "__main__":
    import uvicorn

    settings = Settings.from_environment()
    uvicorn.run("app.main:app", host="0.0.0.0", port=settings.port, reload=False)
