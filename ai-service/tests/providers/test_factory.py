import httpx
import pytest
from app.config import Secret, Settings
from app.providers.deepseek import DeepSeekProvider
from app.providers.errors import PermanentProviderError
from app.providers.factory import get_embedding_provider, get_inference_provider
from app.providers.gemini import GeminiProvider


def test_order_and_missing_keys():
    assert isinstance(
        get_inference_provider(Settings(deepseek_api_key=Secret("d"), gemini_api_key=Secret("g"))),
        DeepSeekProvider,
    )
    assert isinstance(get_inference_provider(Settings(gemini_api_key=Secret("g"))), GeminiProvider)
    assert isinstance(
        get_inference_provider(
            Settings(
                ai_inference_providers="gemini,deepseek",
                deepseek_api_key=Secret("d"),
                gemini_api_key=Secret("g"),
            )
        ),
        GeminiProvider,
    )
    with pytest.raises(PermanentProviderError):
        get_inference_provider(Settings())
    with pytest.raises(PermanentProviderError):
        get_inference_provider(
            Settings(ai_inference_providers="deepseek,unknown", deepseek_api_key=Secret("d"))
        )


def test_embedding_requires_gemini_key():
    with pytest.raises(PermanentProviderError):
        get_embedding_provider(Settings(deepseek_api_key=Secret("d")))
    assert isinstance(get_embedding_provider(Settings(gemini_api_key=Secret("g"))), GeminiProvider)
    assert isinstance(get_embedding_provider(Settings(
        ai_inference_providers="deepseek", gemini_api_key=Secret("g")
    )), GeminiProvider)
    with pytest.raises(PermanentProviderError):
        get_embedding_provider(Settings(embedding_provider="other", gemini_api_key=Secret("g")))


def test_explicit_provider_selection():
    assert isinstance(get_inference_provider(Settings(
        ai_provider="gemini", gemini_api_key=Secret("g"), deepseek_api_key=Secret("d")
    )), GeminiProvider)
    assert isinstance(get_inference_provider(Settings(
        ai_provider="deepseek", deepseek_api_key=Secret("d")
    )), DeepSeekProvider)
    with pytest.raises(PermanentProviderError):
        get_inference_provider(Settings(ai_provider="gemini", deepseek_api_key=Secret("d")))
    with pytest.raises(PermanentProviderError):
        get_inference_provider(Settings(ai_provider="other", gemini_api_key=Secret("g")))


def test_embedding_factory_uses_settings_identity():
    client = get_embedding_provider(Settings(
        gemini_api_key=Secret("g"), gemini_embedding_model="configured-model",
        gemini_embedding_dim=2,
    ))
    client._transport = httpx.MockTransport(
        lambda request: httpx.Response(200, json={"embedding": {"values": [0.1, 0.2]}})
    )
    result = client.embed(["private"])
    assert (result.model, result.dimensions, result.version) == (
        "configured-model", 2, "configured-model"
    )



def test_embedding_dimension_from_environment(monkeypatch):
    monkeypatch.setenv("GEMINI_EMBEDDING_DIM", "2")
    monkeypatch.setenv("GEMINI_API_KEY", "test")
    provider = get_embedding_provider(Settings.from_environment())
    assert provider._embedding_dimensions == 2
