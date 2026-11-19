import pytest
from app.config import Settings


def test_knowledge_defaults_and_overrides(monkeypatch):
    monkeypatch.setenv("AI_KNOWLEDGE_ENABLED", "true")
    monkeypatch.setenv("AI_RAG_TOP_K", "4")
    settings = Settings.from_environment()
    assert settings.ai_knowledge_enabled and settings.ai_rag_top_k == 4
    assert not settings.ai_knowledge_self_review_enabled
    assert settings.ai_rag_chunk_tokens == 600


@pytest.mark.parametrize("name,value", [
    ("AI_KNOWLEDGE_ENABLED", "yes"),
    ("AI_RAG_TOP_K", "0"),
    ("AI_KNOWLEDGE_MAX_ACTIVE_JOBS_PER_SCOPE", "-1"),
    ("AI_EVENT_ACCESS_TIMEOUT_SECONDS", "no"),
    ("AI_RAG_CHUNK_OVERLAP", "600"),
])
def test_invalid_knowledge_settings(monkeypatch, name, value):
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError):
        Settings.from_environment()
