"""Minimal Prometheus metrics for the operational skeleton."""

from prometheus_client import Counter, Gauge

SERVICE_UP = Gauge("ai_service_up", "AI Service process availability")
HTTP_REQUESTS = Counter(
    "ai_service_http_requests_total",
    "AI Service HTTP requests handled",
    ("method", "path", "status"),
)


def mark_request(method: str, path: str, status: int) -> None:
    SERVICE_UP.set(1)
    HTTP_REQUESTS.labels(method=method, path=path, status=str(status)).inc()
