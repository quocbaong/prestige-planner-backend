"""Field-by-field redaction for diagnostic data."""
from collections.abc import Mapping

_SENSITIVE = {"authorization", "x_user_token", "granttoken", "grant_token", "x_service_token",
              "x_ai_execution_grant", "token",
              "access_token", "refresh_token", "client_secret", "api_key", "prompt",
              "output", "model_output"}


def redact_fields(value):
    if isinstance(value, Mapping):
        return {key: "[REDACTED]" if str(key).lower().replace("-", "_") in _SENSITIVE
                else redact_fields(item) for key, item in value.items()}
    if isinstance(value, list | tuple):
        return [redact_fields(item) for item in value]
    return value


def redact_headers(headers):
    return redact_fields(headers)
