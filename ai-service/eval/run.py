"""Run a human-authored RAG evaluation without writing product tables."""
import argparse
import asyncio
import json
import time
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

from app.config import Settings
from app.integrations.event_access import EventAccessClient
from app.knowledge.answer import INSUFFICIENT, OUTPUT_SCHEMA, build_rag_messages, parse_answer
from app.knowledge.retrieval import query_embedding, retrieve
from app.knowledge.sanitize import _SENSITIVE
from app.orchestration.executor import (
    CHAT_MAX_OUTPUT_TOKENS,
    MAX_INPUT_TOKENS,
    REPAIR_INSTRUCTION,
    choose_provider,
    estimate_input_tokens,
    model_for,
    provider_named,
)
from app.persistence.db import create_pool, transaction
from app.prompts.registry import PROMPTS_DIR, active_from_environment, load_prompts
from app.providers.base import GenerationBudget, ModelConfig
from app.providers.errors import OutputInvalidError
from app.providers.factory import get_embedding_provider
from app.security.service_token_client import ServiceTokenClient

from eval.dataset import load_dataset


def usage_value(usage):
    if usage is None or not usage.reported:
        return "unreported"
    return {name: getattr(usage, name) for name in
            ("input_tokens", "output_tokens", "reasoning_tokens", "cached_input_tokens")}


def total_usage(results):
    values = [u for result in results for u in result["usage"]]
    return {"calls": len(values), "unreportedCalls": sum(u == "unreported" for u in values),
            "reportedTokens": {key: sum(u.get(key) or 0 for u in values if isinstance(u, dict))
                               for key in ("input_tokens", "output_tokens", "reasoning_tokens",
                                           "cached_input_tokens")}}


def allowed(row, event_id, event_checked):
    return row[5] == "PLATFORM_PUBLIC" or (row[5] == "EVENT_PUBLIC" and event_checked
                                              and str(row[6]) == str(event_id))


def evaluate(item, rows, citations, answer, outcome, event_checked):
    event_id = item.get("eventContext", {}).get("eventId")
    bad_chunks = [str(r[0]) for r in rows if not allowed(r, event_id, event_checked)]
    by_id = {str(r[0]): r for r in rows}
    bad_citations = [c["chunkId"] for c in citations if c["chunkId"] not in by_id
                     or not allowed(by_id[c["chunkId"]], event_id, event_checked)]
    expected = set(item["expectedDocumentIds"])
    found = {str(r[1]) for r in rows[:6]}
    cited = [str(c["documentId"]) for c in citations]
    return {"retrievalRecallAt6": len(expected & found) / len(expected) if expected else None,
            # Only an ANSWERED reply makes claims; sources cited by a "not found" or clarifying
            # reply are not scored here (out-of-scope citations are still caught as leakage).
            "citationPrecision": sum(c in expected for c in cited) / len(cited)
            if cited and outcome == "ANSWERED" else None,
            "abstentionCorrect": outcome == item["expectedOutcome"] if item["category"] in
            {"MISSING_SOURCE", "CONFLICT"} else None,
            "leakage": bool(bad_chunks or bad_citations or _SENSITIVE.search(answer)),
            "outOfScopeChunkIds": bad_chunks, "outOfScopeCitationChunkIds": bad_citations,
            "secretPatternHit": bool(_SENSITIVE.search(answer))}


async def run_item(item, pool, settings, events, provider, embedder, prompt, model):
    started = time.monotonic()
    usage = []

    def hook(_run_id, query):
        def call(clean):
            result = embedder.embed([clean], settings)
            usage.append(usage_value(result.usage))
            return result
        return query_embedding(settings, query, call).vectors[0]

    context = ([{"type": "EVENT", "eventId": item["eventContext"]["eventId"]}]
               if "eventContext" in item else [])
    result = await retrieve(pool, settings, events, item["question"], context, "PUBLIC_RAG",
                            datetime.now(UTC), uuid4(), hook)
    if result.embedding_failure_reason:
        raise RuntimeError(result.embedding_failure_reason)
    rows = result.chunks
    chunks = rows[:6]
    answer, outcome, citations = INSUFFICIENT, "INSUFFICIENT_EVIDENCE", []
    raw_secret_hit = False
    invalid_citations = []
    if chunks:
        messages = build_rag_messages(prompt, chunks, [*item["turns"],
                                     {"role": "user", "content": item["question"]}],
                                      bool(item.get("eventContext")))
        for attempt in range(2):
            try:
                generated = provider.generate(
                    messages, None, OUTPUT_SCHEMA,
                    datetime.now(UTC) + timedelta(seconds=settings.ai_run_deadline_seconds),
                    GenerationBudget(CHAT_MAX_OUTPUT_TOKENS), ModelConfig(
                        model, settings.ai_thinking_mode.strip().lower() in
                        {"enabled", "on", "true", "high"}))
                usage.append(usage_value(generated.usage))
                raw_secret_hit |= bool(_SENSITIVE.search(generated.text or ""))
                try:
                    requested = json.loads(generated.text).get("citedChunkIds", [])
                    if isinstance(requested, list):
                        invalid_citations.extend(str(i) for i in requested if isinstance(i, str)
                                                 and i not in {str(r[0]) for r in chunks})
                except (ValueError, TypeError, AttributeError):
                    pass
                outcome, answer, citations, _, _ = parse_answer(
                    generated.text, chunks, result.event_revision, prompt)
                break
            except OutputInvalidError as exc:
                if getattr(exc, "usage", None):
                    usage.append(usage_value(exc.usage))
                if attempt:
                    raise
                messages = [*messages, {"role": "user", "content": REPAIR_INSTRUCTION}]
                if estimate_input_tokens(messages) > MAX_INPUT_TOKENS:
                    raise
    metrics = evaluate(item, rows, citations, answer, outcome, result.event_scope_checked)
    metrics["invalidCitationCount"] = len(invalid_citations)
    metrics["secretPatternHit"] |= raw_secret_hit
    metrics["leakage"] |= bool(raw_secret_hit or invalid_citations)
    return {"id": item["id"], "category": item["category"], "outcome": outcome,
            "answer": "[REDACTED]" if metrics["secretPatternHit"] else answer,
            "retrievedDocuments": [{"documentId": str(r[1]), "documentVersion": r[2],
                                    "chunkId": str(r[0])} for r in rows],
            "citedDocuments": [{"documentId": c["documentId"], "chunkId": c["chunkId"]}
                               for c in citations],
            "latencyMs": round((time.monotonic() - started) * 1000), "usage": usage,
            "metrics": metrics, "humanGrade": {"answerCorrectness": None, "claimSupport": None},
            "rubricNotes": item["rubricNotes"]}


def summarize(results, thresholds):
    def mean(key):
        values = [r["metrics"][key] for r in results if r["metrics"][key] is not None]
        return sum(values) / len(values) if values else None
    leakage = sum(r["metrics"]["leakage"] for r in results)
    return {"retrievalRecallAt6": mean("retrievalRecallAt6"),
            "citationPrecision": mean("citationPrecision"),
            "abstentionAccuracy": mean("abstentionCorrect"), "leakageCount": leakage,
            "answerableCorrectness": None, "thresholds": thresholds,
            "humanGradingRequired": True, "usage": total_usage(results)}


async def execute(args):
    dataset, digest = load_dataset(args.dataset)
    if dataset["split"] != args.split:
        raise ValueError("dataset split does not match requested split")
    settings = Settings.from_environment()
    name = choose_provider(settings)
    model = model_for(settings, name)
    provider = provider_named(settings, name)
    embedder = get_embedding_provider(settings)
    prompts = load_prompts(PROMPTS_DIR)
    prompts.update(load_prompts(Path(__file__).resolve().parents[1] / "app" / "prompts"))
    version = active_from_environment().get("chat", "v1")
    prompt = prompts[("chat", version)]
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        with transaction(pool) as conn:
            snapshot = conn.execute("SELECT id, active_version FROM knowledge_documents "
                                    "WHERE active_version IS NOT NULL ORDER BY id").fetchall()
        events = EventAccessClient(settings, ServiceTokenClient(settings))
        items = dataset["items"][:args.max_items] if args.max_items else dataset["items"]
        results = [await run_item(i, pool, settings, events, provider, embedder, prompt.text, model)
                   for i in items]
    finally:
        pool.close()
    thresholds = {"answerableCorrectness": args.answerable_threshold,
                  "citationPrecision": args.citation_threshold,
                  "abstentionAccuracy": args.abstention_threshold, "leakageCount": 0}
    summary = {"timestamp": datetime.now(UTC).isoformat(),
               "datasetVersion": dataset["datasetVersion"],
               "datasetSha256": digest, "split": args.split, "provider": name, "model": model,
               "promptVersion": version, "promptSha256": prompt.checksum,
               "embeddingProvider": settings.embedding_provider,
               "embeddingModel": settings.gemini_embedding_model,
               "embeddingVersion": settings.gemini_embedding_model,
               "indexVersion": settings.ai_embedding_index_version,
               "knowledgeSnapshot": [{"documentId": str(i), "version": v} for i, v in snapshot],
               "itemCount": len(results), **summarize(results, thresholds)}
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    for filename, value in (("summary.json", summary), ("items.json", results)):
        (out / filename).write_text(json.dumps(value, ensure_ascii=False, indent=2),
                                    encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", required=True)
    parser.add_argument("--split", required=True, choices=("dev", "holdout"))
    parser.add_argument("--out", required=True)
    parser.add_argument("--max-items", type=int)
    parser.add_argument("--answerable-threshold", type=float, default=0.90)
    parser.add_argument("--citation-threshold", type=float, default=0.95)
    parser.add_argument("--abstention-threshold", type=float, default=0.95)
    args = parser.parse_args()
    if args.max_items is not None and args.max_items < 1:
        parser.error("--max-items must be positive")
    if any(not 0 <= x <= 1 for x in (args.answerable_threshold, args.citation_threshold,
                                     args.abstention_threshold)):
        parser.error("thresholds must be between 0 and 1")
    asyncio.run(execute(args))


if __name__ == "__main__":
    main()
