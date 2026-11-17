"""Operational endpoints without provider calls."""

import psycopg
from fastapi import APIRouter, Request, Response
from fastapi.responses import JSONResponse
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from app.observability.metrics import mark_request
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, pending_migrations

router = APIRouter()


@router.get("/actuator/health/liveness", response_model=None)
def liveness() -> dict[str, str]:
    """Report process liveness without checking external dependencies."""
    mark_request("GET", "/actuator/health/liveness", 200)
    return {"status": "UP"}


def provider_configured(settings) -> bool:
    providers = (settings.ai_provider or settings.ai_inference_providers).split(",")
    keys = {"deepseek": settings.deepseek_api_key, "gemini": settings.gemini_api_key}
    return any(p.strip() in keys and keys[p.strip()].reveal().strip() for p in providers)


def dependency_status(settings) -> tuple[bool, bool]:
    """Check migrations and the worker's independently recorded heartbeat."""
    worker = False
    try:
        if not all((settings.ai_db_host, settings.ai_db_name, settings.ai_db_user)):
            raise ValueError("Database configuration incomplete")
        migrations = load_migrations(MIGRATIONS_DIR)
        with psycopg.connect(
            host=settings.ai_db_host,
            port=settings.ai_db_port,
            dbname=settings.ai_db_name,
            user=settings.ai_db_user,
            password=settings.ai_db_password.reveal(),
            connect_timeout=2,
            options="-c statement_timeout=1500",
        ) as connection:
            applied = connection.execute(
                "SELECT filename, checksum FROM schema_migrations ORDER BY filename"
            ).fetchall()
            ready = not pending_migrations(migrations, applied)
            if ready:
                worker = connection.execute(
                    "SELECT EXISTS (SELECT 1 FROM ai_worker_capacity WHERE capacity > 0 "
                    "AND heartbeat_at >= now() - (%s * interval '1 second'))",
                    (settings.ai_heartbeat_seconds * 3,),
                ).fetchone()[0]
    except Exception:
        ready = False
    return ready, bool(worker)


@router.get("/actuator/health/readiness", response_model=None)
def readiness(request: Request) -> Response:
    settings = request.app.state.settings
    ready, worker = dependency_status(settings)
    status = 200 if ready else 503
    mark_request("GET", "/actuator/health/readiness", status)
    return JSONResponse(status_code=status, content={
        "status": "UP" if ready else "DOWN",
        "inference": "UP" if ready and worker and provider_configured(settings) else "DEGRADED",
    })


@router.get("/actuator/prometheus", include_in_schema=False)
def prometheus() -> Response:
    """Expose Prometheus text format metrics."""
    mark_request("GET", "/actuator/prometheus", 200)
    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
