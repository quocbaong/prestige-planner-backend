from unittest.mock import MagicMock

from app.api import health
from app.main import app
from fastapi.testclient import TestClient


def test_liveness_and_unconfigured_readiness() -> None:
    with TestClient(app) as client:
        response = client.get("/actuator/health/liveness")
        assert response.status_code == 200
        assert response.json() == {"status": "UP"}
        response = client.get("/actuator/health/readiness")
        assert response.status_code == 503
        assert response.json() == {"status": "DOWN", "inference": "DEGRADED"}
        assert response.headers["x-correlation-id"]


def test_valid_correlation_id_is_echoed() -> None:
    with TestClient(app) as client:
        response = client.get(
            "/actuator/health/readiness",
            headers={"X-Correlation-Id": "ai-test"},
        )
        assert response.status_code == 503
        assert response.headers["x-correlation-id"] == "ai-test"


def test_readiness_checks_migration_history_and_hides_errors(monkeypatch) -> None:
    from app.config import Settings
    from app.main import create_app

    application = create_app(Settings(ai_db_host="db", ai_db_name="ai_db", ai_db_user="owner"))
    migration = health.load_migrations(health.MIGRATIONS_DIR)[0]
    monkeypatch.setattr(health, "load_migrations", lambda _: [migration])
    connection = MagicMock()
    connection.__enter__.return_value = connection
    connect = MagicMock(return_value=connection)
    monkeypatch.setattr(health.psycopg, "connect", connect)
    # Avoid startup's separate prompt registry initialization; exercise the ASGI endpoint directly.
    client = TestClient(application)
    connection.execute.return_value.fetchall.return_value = [
        (migration.filename, migration.checksum)
    ]
    connection.execute.return_value.fetchone.return_value = (True,)
    assert client.get("/actuator/health/readiness").json() == {
        "status": "UP", "inference": "DEGRADED"
    }
    connection.execute.return_value.fetchall.return_value = []
    assert client.get("/actuator/health/readiness").status_code == 503
    connection.execute.return_value.fetchall.return_value = [(migration.filename, "changed")]
    assert client.get("/actuator/health/readiness").status_code == 503
    connect.side_effect = RuntimeError("secret connection details")
    response = client.get("/actuator/health/readiness")
    assert response.status_code == 503
    assert response.json() == {"status": "DOWN", "inference": "DEGRADED"}


def test_invalid_correlation_id_is_replaced() -> None:
    with TestClient(app) as client:
        response = client.get(
            "/actuator/health/liveness",
            headers={"X-Correlation-Id": "contains whitespace"},
        )
        assert response.status_code == 200
        assert response.headers["x-correlation-id"] != "contains whitespace"


def test_readiness_never_contacts_provider(monkeypatch) -> None:
    import httpx
    from app.config import Secret, Settings
    from app.main import create_app

    monkeypatch.setattr(health, "dependency_status", lambda _: (True, True))
    monkeypatch.setattr(httpx, "request", MagicMock(side_effect=AssertionError("provider call")))
    client = TestClient(create_app(Settings()))
    assert client.get("/actuator/health/liveness").json() == {"status": "UP"}
    assert client.get("/actuator/health/readiness").json()["inference"] == "DEGRADED"
    configured = TestClient(create_app(Settings(gemini_api_key=Secret("test"))))
    assert configured.get("/actuator/health/readiness").json()["inference"] == "UP"
    httpx.request.assert_not_called()


def test_prometheus_endpoint_returns_prometheus_format_without_business_routes() -> None:
    with TestClient(app) as client:
        metrics = client.get("/actuator/prometheus")
        assert metrics.status_code == 200
        assert "text/plain" in metrics.headers["content-type"]
        assert "ai_service_up" in metrics.text

        for path in ("/chat", "/generate", "/completion", "/embedding"):
            assert client.get(path).status_code == 404
