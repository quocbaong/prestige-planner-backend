import pytest
from app.config import Settings


def test_settings_use_stable_defaults(monkeypatch: pytest.MonkeyPatch) -> None:
    for variable in ("APP_ENV", "PORT", "LOG_LEVEL", "SERVICE_NAME"):
        monkeypatch.delenv(variable, raising=False)

    assert Settings.from_environment() == Settings()


def test_settings_read_environment_overrides(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("APP_ENV", "docker")
    monkeypatch.setenv("PORT", "8080")
    monkeypatch.setenv("LOG_LEVEL", "debug")
    monkeypatch.setenv("SERVICE_NAME", "ai-runtime")

    assert Settings.from_environment() == Settings(
        app_env="docker",
        port=8080,
        log_level="DEBUG",
        service_name="ai-runtime",
    )


@pytest.mark.parametrize("raw_port", ["not-a-number", "0", "65536"])
def test_settings_reject_invalid_ports(
    monkeypatch: pytest.MonkeyPatch,
    raw_port: str,
) -> None:
    monkeypatch.setenv("PORT", raw_port)

    with pytest.raises(ValueError, match="PORT must be an integer between 1 and 65535"):
        Settings.from_environment()
