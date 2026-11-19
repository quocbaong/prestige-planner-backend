from contextlib import contextmanager
from dataclasses import replace
from datetime import UTC, datetime
from types import SimpleNamespace
from uuid import uuid4

from app.config import Settings
from app.orchestration.executor import Executor, Run
from app.prompts.registry import PROMPTS_DIR, load_prompts


def test_plain_chat_prompt_and_rag_selection(monkeypatch):
    prompts = load_prompts(PROMPTS_DIR)
    plain = prompts[("chat", "v3")].text
    assert all(word in plain for word in ("refunds", "cancellations", "tickets", "fees",
                                          "entry rules", "FAQ", "support"))
    plain_id, rag_id = uuid4(), uuid4()
    run = Run(uuid4(), "user", None, "AI_CHAT", datetime.now(UTC), None, None, None, None)
    selected = []

    class Registry:
        def pin_for_run(self, name):
            assert name == "chat"
            return rag_id, prompts[("chat", "v2")].text

    class Conn:
        def execute(self, statement, args=()):
            if statement.startswith("SELECT id FROM prompt_versions"):
                return SimpleNamespace(fetchone=lambda: (plain_id,))
            selected.append(args[0])

    @contextmanager
    def transaction(_pool):
        yield Conn()

    monkeypatch.setattr("app.orchestration.executor.transaction", transaction)
    monkeypatch.setattr("app.orchestration.executor.choose_provider", lambda _: "deepseek")
    for enabled, expected in ((False, plain_id), (True, rag_id)):
        executor = Executor(None, replace(Settings(), ai_rag_enabled=enabled), Registry(),
                            None, None, None)
        executor._price = lambda *args: SimpleNamespace(version="price")
        executor._load = lambda _: replace(run, prompt_version_id=selected[-1])
        assert executor._pin(run).prompt_version_id == expected
