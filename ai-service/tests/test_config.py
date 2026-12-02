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


def test_copilot_config_defaults(monkeypatch: pytest.MonkeyPatch) -> None:
    for name in (
        "AI_COPILOT_GENERATION_OUTPUT_TOKENS", "AI_IMAGE_OPENAI_ENABLED", "AI_IMAGE_OPENAI_MODEL",
        "AI_IMAGE_CF_ACCOUNT_ID", "AI_IMAGE_CF_API_TOKEN", "AI_IMAGE_CF_MODEL",
        "AI_IMAGE_NEURON_DAILY_CAP", "AI_IMAGE_BANNER_ASPECT_RATIO",
    ):
        monkeypatch.setenv(name, "")

    settings = Settings.from_environment()
    assert settings.ai_copilot_generation_output_tokens == 3000
    assert settings.ai_image_openai_enabled is False
    assert settings.ai_image_openai_model == "gpt-image-2"
    assert settings.ai_image_cf_account_id == ""
    assert settings.ai_image_cf_api_token.reveal() == ""
    assert settings.ai_image_cf_model == "@cf/black-forest-labs/flux-2-klein-4b"
    assert settings.ai_image_neuron_daily_cap == 9900
    assert settings.ai_image_banner_aspect_ratio == "16:9"


def test_copilot_config_overrides(monkeypatch: pytest.MonkeyPatch) -> None:
    variables = {
        "AI_COPILOT_GENERATION_OUTPUT_TOKENS": "2000",
        "AI_IMAGE_OPENAI_ENABLED": "true",
        "AI_IMAGE_OPENAI_MODEL": "openai-model",
        "AI_IMAGE_CF_ACCOUNT_ID": "account-id",
        "AI_IMAGE_CF_API_TOKEN": "example-test-token",
        "AI_IMAGE_NEURON_DAILY_CAP": "8500",
        "AI_IMAGE_BANNER_ASPECT_RATIO": "4:3",
    }
    for name, value in variables.items():
        monkeypatch.setenv(name, value)

    settings = Settings.from_environment()
    assert settings.ai_copilot_generation_output_tokens == 2000
    assert settings.ai_image_openai_enabled is True
    assert settings.ai_image_openai_model == "openai-model"
    assert settings.ai_image_cf_account_id == "account-id"
    assert settings.ai_image_cf_api_token.reveal() == "example-test-token"
    assert "example-test-token" not in repr(settings)
    assert repr(settings.ai_image_cf_api_token) == "Secret('********')"
    assert settings.ai_image_cf_model == "@cf/black-forest-labs/flux-2-klein-4b"
    assert settings.ai_image_neuron_daily_cap == 8500
    assert settings.ai_image_banner_aspect_ratio == "4:3"


def test_unsupported_cloudflare_image_model_fails_during_settings_load(monkeypatch):
    monkeypatch.setenv("AI_IMAGE_CF_MODEL", "@cf/black-forest-labs/flux-1-schnell")
    with pytest.raises(ValueError, match="Unsupported AI_IMAGE_CF_MODEL"):
        Settings.from_environment()


@pytest.mark.parametrize("raw", ["0", "3001", "invalid"])
def test_copilot_rejects_invalid_output_tokens(monkeypatch: pytest.MonkeyPatch, raw: str) -> None:
    monkeypatch.setenv("AI_COPILOT_GENERATION_OUTPUT_TOKENS", raw)
    with pytest.raises(ValueError, match="Invalid AI_COPILOT_GENERATION_OUTPUT_TOKENS"):
        Settings.from_environment()
