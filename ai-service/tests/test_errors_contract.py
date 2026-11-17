from app.config import Settings
from app.core.errors import AiError
from app.main import create_app
from fastapi.testclient import TestClient
from pydantic import BaseModel


class Payload(BaseModel):
    count: int


def test_error_envelopes_and_correlation() -> None:
    app = create_app(Settings())

    @app.post("/validate")
    def validate(payload: Payload):
        return payload

    @app.get("/failure")
    def failure():
        raise RuntimeError("private stack content")

    @app.get("/known")
    def known():
        raise AiError("AI_EXAMPLE", 409, "Conflict")

    with TestClient(app) as client:
        for path, method, body, status, code in (
            ("/validate", "post", {"count": "wrong"}, 422, "AI_INPUT_INVALID"),
            ("/failure", "get", None, 500, "AI_INTERNAL_ERROR"),
            ("/known", "get", None, 409, "AI_EXAMPLE"),
        ):
            response = client.request(
                method, path, json=body, headers={"X-Correlation-ID": "test-id"}
            )
            assert response.status_code == status
            data = response.json()
            assert data["code"] == code
            assert data["correlationId"] == response.headers["X-Correlation-ID"] == "test-id"
            assert isinstance(data["details"], list)
            assert "private stack content" not in response.text
            if status == 422:
                assert set(data["details"][0]) == {"field", "reason"}
