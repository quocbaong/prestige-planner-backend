"""Operational endpoints only; no AI business endpoint is exposed in AI service."""

from fastapi import APIRouter, Response
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from app.observability.metrics import mark_request

router = APIRouter()


@router.get("/actuator/health/liveness", response_model=None)
def liveness() -> dict[str, str]:
    """Report process liveness without checking external dependencies."""
    mark_request("GET", "/actuator/health/liveness", 200)
    return {"status": "UP"}


@router.get("/actuator/health/readiness", response_model=None)
def readiness() -> dict[str, str]:
    """Report skeleton readiness; no database, broker, or model is required."""
    mark_request("GET", "/actuator/health/readiness", 200)
    return {"status": "UP"}


@router.get("/actuator/prometheus", include_in_schema=False)
def prometheus() -> Response:
    """Expose Prometheus text format metrics."""
    mark_request("GET", "/actuator/prometheus", 200)
    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
