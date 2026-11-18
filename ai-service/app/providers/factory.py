"""Select configured providers before any request is made."""

from app.config import Settings
from app.providers.deepseek import DeepSeekProvider
from app.providers.errors import PermanentProviderError
from app.providers.gemini import GeminiProvider


def get_inference_provider(settings: Settings):
    providers = [item.strip() for item in (
        settings.ai_provider or settings.ai_inference_providers
    ).split(",")]
    if not providers or any(item not in {"deepseek", "gemini"} for item in providers):
        raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
    for provider in providers:
        key = settings.deepseek_api_key if provider == "deepseek" else settings.gemini_api_key
        if key.reveal().strip():
            cls = DeepSeekProvider if provider == "deepseek" else GeminiProvider
            default_url = (
                "https://api.deepseek.com"
                if provider == "deepseek"
                else "https://generativelanguage.googleapis.com"
            )
            return cls(
                base_url=settings.ai_base_url or default_url,
                api_key=key,
                timeout=settings.ai_provider_timeout_seconds,
            )
    raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")


def get_embedding_provider(settings: Settings):
    if settings.embedding_provider != "gemini" or not settings.gemini_api_key.reveal().strip():
        raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
    return GeminiProvider(
        base_url="https://generativelanguage.googleapis.com",
        api_key=settings.gemini_api_key,
        timeout=settings.ai_provider_timeout_seconds,
        embedding_model=settings.gemini_embedding_model,
        embedding_dimensions=settings.gemini_embedding_dim,
    )
