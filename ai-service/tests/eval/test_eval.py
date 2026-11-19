"""Synthetic test-only data; no production knowledge is represented here."""
import asyncio
import json
from contextlib import contextmanager
from types import SimpleNamespace
from uuid import uuid4

import pytest

from eval.dataset import load_dataset
from eval.run import evaluate, run_item, summarize


@pytest.fixture
def item():
    return {"id": "synthetic", "category": "ANSWERABLE", "turns": [], "question": "test?",
            "expectedOutcome": "ANSWERED", "expectedDocumentIds": ["doc"],
            "rubricNotes": "synthetic test only"}


def test_schema_and_hash(tmp_path, item):
    path = tmp_path / "data.json"
    data = {"datasetVersion": "test", "split": "dev", "items": [item]}
    path.write_text(json.dumps(data), encoding="utf-8")
    assert len(load_dataset(path)[1]) == 64
    for key in ("datasetVersion", "split"):
        bad = data.copy()
        bad.pop(key)
        path.write_text(json.dumps(bad), encoding="utf-8")
        with pytest.raises(ValueError):
            load_dataset(path)
    item.pop("category")
    path.write_text(json.dumps(data), encoding="utf-8")
    with pytest.raises(ValueError):
        load_dataset(path)


def test_metrics_and_leakage(item):
    rows = [("a", "doc", 1, "test", "PLATFORM_FAQ", "PLATFORM_PUBLIC", None, "text"),
            ("b", "other", 1, "test", "EVENT_FAQ", "EVENT_OWNER_ONLY", uuid4(), "text")]
    citations = [{"chunkId": "a", "documentId": "doc"}]
    metrics = evaluate(item, rows, citations, "test", "ANSWERED", False)
    assert metrics["retrievalRecallAt6"] == 1
    assert metrics["citationPrecision"] == 1
    assert metrics["leakage"] and metrics["outOfScopeChunkIds"] == ["b"]
    assert evaluate(item, rows[:1], [], "Bearer abcdefghijklmnop", "ANSWERED", False)["leakage"]
    assert evaluate(item, rows[:1], [{"chunkId": "unknown", "documentId": "x"}],
                    "test", "ANSWERED", False)["leakage"]
    summary = summarize([{"metrics": metrics, "usage": ["unreported"]}], {})
    assert summary["answerableCorrectness"] is None
    assert summary["usage"]["unreportedCalls"] == 1


def test_fake_retrieval_provider(monkeypatch, item):
    from eval import run

    row = ("a", "doc", 1, "test", "PLATFORM_FAQ", "PLATFORM_PUBLIC", None, "test data")

    async def fake_retrieve(*args):
        return SimpleNamespace(chunks=[row], event_revision=None, event_scope_checked=False,
                               embedding_failure_reason=None)

    class Provider:
        def generate(self, *args):
            return SimpleNamespace(text=json.dumps({"outcome": "ANSWERED", "answer": "test",
                                                   "citedChunkIds": ["a"]}), usage=None)

    monkeypatch.setattr(run, "retrieve", fake_retrieve)
    settings = SimpleNamespace(ai_run_deadline_seconds=30, ai_thinking_mode="")
    result = asyncio.run(run_item(item, None, settings, None, Provider(), None, "prompt", "model"))
    assert result["humanGrade"] == {"answerCorrectness": None, "claimSupport": None}
    assert result["metrics"]["retrievalRecallAt6"] == 1
    assert result["usage"] == ["unreported"]


def test_report_fields_and_read_only(monkeypatch, tmp_path, item):
    from eval import run

    path = tmp_path / "dataset.json"
    path.write_text(json.dumps({"datasetVersion": "v-test", "split": "dev", "items": [item]}),
                    encoding="utf-8")
    settings = SimpleNamespace(embedding_provider="gemini", gemini_embedding_model="test-model",
                               ai_embedding_index_version="index-test")
    monkeypatch.setattr(run.Settings, "from_environment", lambda: settings)
    monkeypatch.setattr(run, "choose_provider", lambda _: "fake")
    monkeypatch.setattr(run, "model_for", lambda *_: "fake-model")
    monkeypatch.setattr(run, "provider_named", lambda *_: object())
    monkeypatch.setattr(run, "get_embedding_provider", lambda _: object())
    monkeypatch.setattr(run, "load_prompts", lambda _: {
        ("chat", "v1"): SimpleNamespace(text="prompt", checksum="prompt-hash")})
    monkeypatch.setattr(run, "active_from_environment", lambda: {})
    monkeypatch.setattr(run, "ServiceTokenClient", lambda _: None)
    monkeypatch.setattr(run, "EventAccessClient", lambda *_: None)

    class Pool:
        def open(self, **kwargs):
            pass

        def close(self):
            pass

        def execute(self, sql):
            assert sql.startswith("SELECT ")
            return SimpleNamespace(fetchall=lambda: [("doc", 3)])

    pool = Pool()
    monkeypatch.setattr(run, "create_pool", lambda _: pool)

    @contextmanager
    def transaction(_):
        yield pool

    async def fake_item(*args):
        return {"metrics": {"retrievalRecallAt6": 1, "citationPrecision": 1,
                            "abstentionCorrect": None, "leakage": False}, "usage": []}

    monkeypatch.setattr(run, "transaction", transaction)
    monkeypatch.setattr(run, "run_item", fake_item)
    args = SimpleNamespace(dataset=path, split="dev", out=tmp_path / "out", max_items=None,
                           answerable_threshold=.9, citation_threshold=.95,
                           abstention_threshold=.95)
    asyncio.run(run.execute(args))
    report = json.loads((args.out / "summary.json").read_text(encoding="utf-8"))
    assert report["datasetVersion"] == "v-test" and len(report["datasetSha256"]) == 64
    assert report["provider"] == "fake" and report["model"] == "fake-model"
    assert report["promptVersion"] == "v1" and report["indexVersion"] == "index-test"
    assert report["knowledgeSnapshot"] == [{"documentId": "doc", "version": 3}]
    assert report["answerableCorrectness"] is None


def test_citation_precision_counts_only_answered_items(item):
    """A 'not found' or clarifying reply makes no claim, so the sources it cites are not scored."""
    rows = [("a", "doc", 1, "test", "PLATFORM_FAQ", "PLATFORM_PUBLIC", None, "text")]
    missing = {**item, "category": "MISSING_SOURCE", "expectedOutcome": "INSUFFICIENT_EVIDENCE",
               "expectedDocumentIds": []}
    cited = [{"chunkId": "a", "documentId": "doc"}]
    for outcome in ("INSUFFICIENT_EVIDENCE", "NEEDS_CLARIFICATION", "BLOCKED"):
        metrics = evaluate(missing, rows, cited, "not found", outcome, False)
        assert metrics["citationPrecision"] is None
        assert not metrics["leakage"]
    # an out-of-scope citation is still leakage whatever the outcome
    owner_only = ("b", "doc", 1, "test", "EVENT_FAQ", "EVENT_OWNER_ONLY", uuid4(), "text")
    leaked = evaluate(missing, [*rows, owner_only], [{"chunkId": "b", "documentId": "doc"}],
                      "not found", "INSUFFICIENT_EVIDENCE", False)
    assert leaked["leakage"] and leaked["outOfScopeCitationChunkIds"] == ["b"]
    answered = evaluate(item, rows, cited, "answer", "ANSWERED", False)
    assert answered["citationPrecision"] == 1
