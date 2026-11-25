import asyncio
import threading
from contextlib import contextmanager
from datetime import UTC, datetime
from types import SimpleNamespace
from uuid import uuid4

import pytest
from app.knowledge.retrieval import build_scopes, retrieve
from app.knowledge.rrf import fuse


def test_rrf():
    scores = fuse([["a", "b"], ["b", "c"]])
    assert scores["b"] == pytest.approx(1 / 62 + 1 / 61)
    assert scores["a"] == pytest.approx(1 / 61)
    with pytest.raises(ValueError):
        fuse([], 0)


@pytest.mark.anyio
async def test_scopes_fail_closed():
    event = uuid4()
    refs = [{"type": "EVENT", "eventId": str(event)}]

    class Client:
        async def read_public(self, event_id):
            assert event_id == event
            return SimpleNamespace(allowed=True, revision="rev")

    result = await build_scopes(refs, "PUBLIC_RAG", Client())
    assert result.event_id == event and result.event_scope_checked
    assert result.event_revision == "rev"
    assert (await build_scopes([], "PUBLIC_RAG", Client())).event_id is None
    # A personal (DELEGATED) run still reads PUBLIC knowledge, same scopes as PUBLIC_RAG.
    delegated = await build_scopes(refs, "DELEGATED", Client())
    assert delegated.platform and delegated.event_id == event and delegated.event_scope_checked
    assert not (await build_scopes(refs, "UNKNOWN_MODE", Client())).platform

    class Denied:
        async def read_public(self, event_id):
            return SimpleNamespace(allowed=False, revision="rev")

    class Unavailable:
        async def read_public(self, event_id):
            raise RuntimeError()

    for client in (Denied(), Unavailable()):
        result = await build_scopes(refs, "PUBLIC_RAG", client)
        assert result.platform and result.event_id is None and not result.event_scope_checked


@pytest.mark.anyio
async def test_empty_candidates_skip_embedding(monkeypatch):
    class Conn:
        def execute(self, statement, params):
            assert "count(*)" in statement and "EVENT_PUBLIC" in statement
            return SimpleNamespace(fetchone=lambda: (0,))

    @contextmanager
    def transaction(_pool):
        yield Conn()

    monkeypatch.setattr("app.knowledge.retrieval.transaction", transaction)
    settings = SimpleNamespace(ai_rag_enabled=True, ai_embedding_index_version="v1",
                               ai_rag_top_k=6, gemini_embedding_model="model")

    def embedding(*args):
        pytest.fail("embedding must not be called")

    result = await retrieve(None, settings, None, "question", [], "PUBLIC_RAG",
                            datetime.now(UTC), uuid4(), embedding)
    assert result.chunks == [] and result.embedding_failure_reason is None


def test_slow_embedding_does_not_block_event_loop(monkeypatch):
    started = threading.Event()
    release = threading.Event()
    progressed = []

    class Conn:
        def execute(self, statement, params):
            return SimpleNamespace(fetchone=lambda: (1,), fetchall=lambda: [])

    @contextmanager
    def transaction(_pool):
        yield Conn()

    def embedding(run_id, query):
        started.set()
        progressed.append(release.wait(timeout=2))
        return [0.0] * 768

    async def exercise():
        settings = SimpleNamespace(ai_rag_enabled=True, ai_embedding_index_version="v1",
                                   ai_rag_top_k=6, gemini_embedding_model="model")
        task = asyncio.create_task(retrieve(None, settings, None, "question", [], "PUBLIC_RAG",
                                            datetime.now(UTC), uuid4(), embedding))
        try:
            assert await asyncio.to_thread(started.wait, 1)
            release.set()
            result = await task
            assert result.embedding_failure_reason is None
        finally:
            release.set()

    monkeypatch.setattr("app.knowledge.retrieval.transaction", transaction)
    asyncio.run(exercise())
    assert progressed == [True]
