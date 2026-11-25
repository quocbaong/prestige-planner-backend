"""Small JSON logger with request correlation context and no payload logging."""

import json
import logging
import re
import sys
from contextvars import ContextVar
from datetime import UTC, datetime

correlation_id_context: ContextVar[str] = ContextVar("correlation_id", default="")
UVICORN_LOGGERS = ("uvicorn", "uvicorn.error", "uvicorn.access")

_SENSITIVE = re.compile(
    r"(?i)^(authorization|x[-_]user[-_]token|grant[-_]?token|x[-_]ai[-_]execution[-_]grant|.*api[-_]?key|prompt|output|body)$"
)
_INLINE = re.compile(
    r"""(?i)(["']?(?:authorization|x[-_]user[-_]token|grant[-_]?token|x[-_]ai[-_]execution[-_]grant|"""
    r"""[\w-]*api[-_]?key|prompt|output|body)["']?\s*[:=]\s*)"""
    r"""(bearer\s+[^\s,}]+|"[^"]*"|'[^']*'|[^\s,}]+)"""
)


def _redact(value):
    if isinstance(value, dict):
        return {key: "[REDACTED]" if _SENSITIVE.match(str(key)) else _redact(val)
                for key, val in value.items()}
    if isinstance(value, tuple):
        return tuple(_redact(item) for item in value)
    if isinstance(value, list):
        return [_redact(item) for item in value]
    if isinstance(value, str):
        return _INLINE.sub(r"\1[REDACTED]", value)
    return value


class RedactionFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        if not isinstance(record.msg, str):
            record.msg = _redact(record.msg)
        record.args = _redact(record.args)
        record.msg = _redact(record.getMessage())
        record.args = ()
        for key, value in list(record.__dict__.items()):
            if key not in {"msg", "args"}:
                record.__dict__[key] = "[REDACTED]" if _SENSITIVE.match(key) else _redact(value)
        return True


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        entry = {
            "timestamp": datetime.now(UTC).isoformat().replace("+00:00", "Z"),
            "level": record.levelname,
            "service": "ai-service",
            "logger": record.name,
            "message": record.getMessage(),
        }
        correlation_id = correlation_id_context.get()
        if correlation_id:
            entry["correlationId"] = correlation_id
        event = getattr(record, "event", None)
        if event:
            entry["event"] = event
        return json.dumps(entry, ensure_ascii=False)


def configure_logging(level: str, redaction_enabled: bool = True) -> None:
    """Configure application and Uvicorn logs as JSON on stdout."""
    root = logging.getLogger()
    root.setLevel(level)
    handler = logging.StreamHandler(sys.stdout)
    if redaction_enabled:
        handler.addFilter(RedactionFilter())
    handler.setFormatter(JsonFormatter())
    root.handlers.clear()
    root.addHandler(handler)

    # Uvicorn installs dedicated non-propagating handlers before importing the
    # ASGI application. Replace them after import so container output remains
    # consistently structured instead of mixing JSON and plaintext records.
    for logger_name in UVICORN_LOGGERS:
        uvicorn_logger = logging.getLogger(logger_name)
        uvicorn_logger.setLevel(level)
        uvicorn_logger.handlers.clear()
        uvicorn_logger.addHandler(handler)
        uvicorn_logger.propagate = False
