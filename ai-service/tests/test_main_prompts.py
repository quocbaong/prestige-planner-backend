from contextlib import contextmanager

import pytest
from app.config import Settings
from app.main import create_app
from fastapi.testclient import TestClient


def test_startup_initializes_registry_and_refuses_errors(monkeypatch):
    import app.main as main

    @contextmanager
    def pool(_settings):
        yield object()

    monkeypatch.setattr(main, "create_pool", pool)
    sentinel = object()
    monkeypatch.setattr(main, "PromptRegistry", lambda *args: sentinel)
    app = create_app(Settings(ai_enabled=True))
    with TestClient(app):
        assert app.state.prompt_registry is sentinel

    def fail(*args):
        raise ValueError("Checksum changed")

    monkeypatch.setattr(main, "PromptRegistry", fail)
    with pytest.raises(ValueError, match="Checksum changed"), TestClient(app):
        pass
