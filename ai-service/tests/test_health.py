from app.main import app
from fastapi.testclient import TestClient


def test_health_endpoints_return_stable_up_response() -> None:
    with TestClient(app) as client:
        for path in ("/actuator/health/liveness", "/actuator/health/readiness"):
            response = client.get(path)
            assert response.status_code == 200
            assert response.json() == {"status": "UP"}
            assert response.headers["x-correlation-id"]


def test_valid_correlation_id_is_echoed() -> None:
    with TestClient(app) as client:
        response = client.get(
            "/actuator/health/readiness",
            headers={"X-Correlation-Id": "phase10-test"},
        )
        assert response.status_code == 200
        assert response.headers["x-correlation-id"] == "phase10-test"


def test_invalid_correlation_id_is_replaced() -> None:
    with TestClient(app) as client:
        response = client.get(
            "/actuator/health/liveness",
            headers={"X-Correlation-Id": "contains whitespace"},
        )
        assert response.status_code == 200
        assert response.headers["x-correlation-id"] != "contains whitespace"


def test_prometheus_endpoint_returns_prometheus_format_without_business_routes() -> None:
    with TestClient(app) as client:
        metrics = client.get("/actuator/prometheus")
        assert metrics.status_code == 200
        assert "text/plain" in metrics.headers["content-type"]
        assert "ai_service_up" in metrics.text

        for path in ("/chat", "/generate", "/completion", "/embedding"):
            assert client.get(path).status_code == 404
