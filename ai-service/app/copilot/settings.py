"""Database-backed Copilot settings. Callers own the transaction and authorization."""

from app.core.errors import AiError

BANNER_DAILY_LIMIT = "banner.dailyGenerationsPerOrganizer"
_LIMITS = {str(limit): limit for limit in range(1, 11)}


def get_banner_daily_limit(connection) -> int:
    """Read the current limit on each admission."""
    row = connection.execute(
        "SELECT setting_value, value_type FROM ai_settings WHERE setting_key = %s",
        (BANNER_DAILY_LIMIT,),
    ).fetchone()
    if row is None or row[1] != "integer" or row[0] not in _LIMITS:
        raise AiError("AI_SERVICE_UNAVAILABLE", 503, "Banner quota setting unavailable")
    return _LIMITS[row[0]]


def set_setting(connection, key: str, value: str | int, *, updated_by: str) -> int:
    if key != BANNER_DAILY_LIMIT:
        raise AiError("AI_INPUT_INVALID", 422, "Unknown AI setting")
    if type(value) not in (str, int) or str(value) not in _LIMITS:
        raise AiError("AI_INPUT_INVALID", 422, "Banner quota must be an integer between 1 and 10")
    canonical = str(value)
    connection.execute(
        """
        INSERT INTO ai_settings (setting_key, setting_value, value_type, updated_at, updated_by)
        VALUES (%s, %s, 'integer', now(), %s)
        ON CONFLICT (setting_key) DO UPDATE
        SET setting_value = EXCLUDED.setting_value, value_type = EXCLUDED.value_type,
            updated_at = EXCLUDED.updated_at, updated_by = EXCLUDED.updated_by
        """,
        (key, canonical, updated_by),
    )
    return _LIMITS[canonical]
