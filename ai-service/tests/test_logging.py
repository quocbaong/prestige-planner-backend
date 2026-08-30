import json
import logging

from app.observability.logging import UVICORN_LOGGERS, JsonFormatter, configure_logging


def test_application_and_uvicorn_loggers_use_json_handlers() -> None:
    configure_logging("INFO")

    root = logging.getLogger()
    assert len(root.handlers) == 1
    assert isinstance(root.handlers[0].formatter, JsonFormatter)

    for logger_name in UVICORN_LOGGERS:
        logger = logging.getLogger(logger_name)
        assert logger.level == logging.INFO
        assert logger.propagate is False
        assert logger.handlers == root.handlers
        assert isinstance(logger.handlers[0].formatter, JsonFormatter)


def test_json_formatter_preserves_operational_metadata() -> None:
    record = logging.LogRecord(
        name="uvicorn.access",
        level=logging.INFO,
        pathname=__file__,
        lineno=1,
        msg="GET /actuator/health/readiness 200",
        args=(),
        exc_info=None,
    )

    payload = json.loads(JsonFormatter().format(record))

    assert payload["level"] == "INFO"
    assert payload["service"] == "ai-service"
    assert payload["logger"] == "uvicorn.access"
    assert payload["message"] == "GET /actuator/health/readiness 200"
