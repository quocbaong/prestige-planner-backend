import logging

import pytest
from app.config import Settings
from app.observability.logging import RedactionFilter


@pytest.mark.parametrize(
    ("name", "value"),
    [("AI_PROVIDER", "invalid"), ("AI_BASE_URL", "https://evil.example"),
     ("EMBEDDING_DIMENSIONS", "0")],
)
def test_invalid_settings(monkeypatch, name, value):
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError, match=name) as exc:
        Settings.from_environment()
    assert value not in str(exc.value)


def test_secrets_are_not_rendered(monkeypatch):
    for name in (
        "DEEPSEEK_API_KEY", "GEMINI_API_KEY", "AI_DB_PASSWORD",
        "SERVICE_CLIENT_SECRET_AI_SERVICE", "AI_RESULT_ENCRYPTION_KEY",
    ):
        monkeypatch.setenv(name, "dummy-sensitive-value")
    settings = Settings.from_environment()
    assert "dummy-sensitive-value" not in repr(settings)
    assert "dummy-sensitive-value" not in str(settings)
    record = logging.LogRecord("test", logging.INFO, __file__, 1, "%s", (settings,), None)
    assert "dummy-sensitive-value" not in record.getMessage()


def test_log_filter_masks_nested_headers_and_inline_values():
    record = logging.LogRecord(
        "test", logging.INFO, __file__, 1, "%s",
        ({"headers": {"Authorization": "Bearer abc", "X-AI-Execution-Grant": "grant"},
          "api_key": "key", "prompt": "private"},), None,
    )
    RedactionFilter().filter(record)
    assert all(
        secret not in record.getMessage() for secret in ("abc", "'grant'", "'key'", "private")
    )


def test_invalid_queue_depth_rejected_at_startup(monkeypatch):
    monkeypatch.setenv("AI_MAX_QUEUE_DEPTH", "invalid")
    with pytest.raises(ValueError, match="AI_MAX_QUEUE_DEPTH"):
        Settings.from_environment()
