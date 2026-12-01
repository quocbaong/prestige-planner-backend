from contextlib import contextmanager
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from uuid import uuid4

import pytest
from app.prompts.registry import (
    PostgresPromptRepository,
    PromptRegistry,
    active_from_environment,
    load_prompts,
)


@pytest.fixture
def prompt_dir():
    with TemporaryDirectory(prefix="ai-prompt-tests-") as directory:
        yield Path(directory)


class FakeConnection:
    def __init__(self):
        self.rows = {}

    @contextmanager
    def transaction(self):
        snapshot = {key: value.copy() for key, value in self.rows.items()}
        try:
            yield
        except Exception:
            self.rows = snapshot
            raise

    def execute(self, query, args=()):
        result = None
        if query.startswith("SELECT id, checksum"):
            row = self.rows.get(args)
            result = (row["id"], row["checksum"]) if row else None
        elif query.startswith("INSERT"):
            prompt_id, name, version, checksum = args
            self.rows[(name, version)] = {"id": prompt_id, "checksum": checksum, "active": False}
        elif query.startswith("SELECT version"):
            result = next(((version,) for (name, version), row in self.rows.items()
                           if name == args[0] and row["active"]), None)
        elif "SET activated_at = NULL" in query:
            for (name, _), row in self.rows.items():
                if name == args[0]:
                    row["active"] = False
        elif "SET activated_at = now()" in query:
            next(row for row in self.rows.values() if row["id"] == args[0])["active"] = True
        return FakeResult(result)


class FakeResult:
    def __init__(self, row):
        self.row = row

    def fetchone(self):
        return self.row


class FakePool:
    def __init__(self):
        self.conn = FakeConnection()

    @contextmanager
    def connection(self):
        yield self.conn


def write_prompt(directory, version, text):
    folder = directory / "system"
    folder.mkdir(exist_ok=True)
    (folder / f"{version}.md").write_text(text, encoding="utf-8")


def test_immutability_and_transaction_rollback(prompt_dir):
    write_prompt(prompt_dir, "v1", "original")
    pool = FakePool()
    repo = PostgresPromptRepository(pool)
    PromptRegistry(repo, prompt_dir, {"system": "v1"})
    write_prompt(prompt_dir, "v1", "changed")
    with pytest.raises(ValueError, match="Checksum changed for prompt version system:v1"):
        PromptRegistry(repo, prompt_dir, {"system": "v1"})
    assert len(pool.conn.rows) == 1


def test_rollback_pins_and_safe_audit(prompt_dir, caplog, monkeypatch):
    write_prompt(prompt_dir, "v1", "secret prompt one")
    write_prompt(prompt_dir, "v2", "secret prompt two")
    repo = PostgresPromptRepository(FakePool())
    with caplog.at_level("INFO", logger="app.prompts.registry"):
        monkeypatch.setenv("AI_PROMPT_ACTIVE", "system:v2")
        first = PromptRegistry(repo, prompt_dir, active_from_environment())
        pinned_id, pinned_text = first.pin_for_run("system")
        restarted = PromptRegistry(repo, prompt_dir, active_from_environment())
        assert restarted.pin_for_run("system") == (pinned_id, pinned_text)
        monkeypatch.setenv("AI_PROMPT_ACTIVE", "system:v1")
        second = PromptRegistry(repo, prompt_dir, active_from_environment())
    assert second.pin_for_run("system")[0] != pinned_id
    assert second.lookup(pinned_id) == pinned_text
    # The executor retains the ID for the attempt and resolves it after a rollback.
    assert (pinned_id, second.lookup(pinned_id)) == (pinned_id, pinned_text)
    assert first.pin_for_run("system") == (pinned_id, pinned_text)
    assert len(caplog.records) == 1
    message = caplog.records[0].getMessage()
    checksum = sha256(b"secret prompt one").hexdigest()
    assert message == (
        "prompt activation changed name=system old_version=v2 "
        f"new_version=v1 checksum={checksum}"
    )
    assert "secret prompt" not in message
    with pytest.raises(KeyError):
        second.lookup(uuid4())


def test_active_configuration(monkeypatch):
    monkeypatch.setenv("AI_PROMPT_ACTIVE", "system:v2,other:v1")
    assert active_from_environment() == {"system": "v2", "other": "v1"}
    monkeypatch.setenv("AI_PROMPT_ACTIVE", "system:v1,system:v2")
    with pytest.raises(ValueError, match="Duplicate"):
        active_from_environment()


def test_prompt_repr_does_not_expose_text(prompt_dir):
    write_prompt(prompt_dir, "v1", "private prompt content")
    prompt = load_prompts(prompt_dir)[("system", "v1")]
    assert "private prompt content" not in repr(prompt)


def test_copilot_family_registers_alongside_existing_chat_versions():
    from app.copilot.schemas import TEXT_ARTIFACT_MODELS
    from app.prompts.registry import PROMPTS_DIR, copilot_prompt_name

    pool = FakePool()
    registry = PromptRegistry(PostgresPromptRepository(pool), PROMPTS_DIR, {"chat": "v6"})
    expected = {copilot_prompt_name(kind) for kind in TEXT_ARTIFACT_MODELS}
    expected.add(copilot_prompt_name("BANNER"))
    assert {name for name, version in pool.conn.rows if name.startswith("copilot.")} == expected
    for name in expected:
        prompt_id, prompt = registry.pin_for_run(name)
        newest = max((v for n, v in pool.conn.rows if n == name), key=lambda v: int(v[1:]))
        assert pool.conn.rows[name, newest]["id"] == prompt_id
        assert prompt == registry.lookup(prompt_id, name=name)
        with pytest.raises(KeyError):
            registry.lookup(prompt_id, name="chat")
    assert pool.conn.rows["chat", "v6"]["active"]
    assert not pool.conn.rows["chat", "v1"]["active"]


def test_copilot_prompt_files_use_lf():
    from app.prompts.registry import COPILOT_PROMPTS_DIR

    files = [path for path in COPILOT_PROMPTS_DIR.rglob("*")
             if path.is_file() and path.suffix in {".md", ".txt"}]
    assert len(list(COPILOT_PROMPTS_DIR.glob("*/v1.md"))) == 9
    assert [path for path in files if b"\r" in path.read_bytes()] == []
