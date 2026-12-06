"""Run a human-authored RAG evaluation without writing product tables."""
import argparse
import asyncio
import json
import time
import unicodedata
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import UUID, uuid4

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
from app.orchestration.tool_answer import TOOL_SCHEMA, parse_tool_answer
from app.security.service_token_client import ServiceTokenClient
from app.tools.execute import ToolResult
from app.tools.registry import DECLARATIONS, ToolRejected, validate

from eval.dataset import load_dataset

TOOL_DECLARATIONS = [{"type": "function", "function": item} for item in DECLARATIONS]
# What the real executor hands the model when an owner read finds nothing (app/tools/execute.py).
NOT_FOUND = {"message": "không tìm thấy hoặc không có quyền"}
MAX_TOOL_CALLS, MAX_TOOL_ROUNDS = 6, 3  # the executor's own caps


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


def fold(text):
    """Lower case, no Vietnamese diacritics, single spaces: "Đà Nẵng" matches "da nang"."""
    text = unicodedata.normalize("NFD", str(text).lower().replace("đ", "d"))
    return " ".join("".join(c for c in text if not unicodedata.combining(c)).split())


def answer_correct(item, outcome, answer):
    """Automatic grade: the expected outcome, every required fact present, no forbidden one."""
    if outcome != item["expectedOutcome"]:
        return False
    text = fold(answer)
    return (all(fold(need) in text for need in item.get("mustInclude", []))
            and not any(fold(bad) in text for bad in item.get("mustNotInclude", [])))


def tool_metrics(item, calls):
    """Selection is right when every expected tool was called and nothing outside expected +
    allowedExtraTools was ([] expected and no extras = must answer without tools).
    Arguments are right when, for every expected tool that lists arguments, one call of that
    tool carries each listed value (folded substring, so "Đà Nẵng" matches "da nang")."""
    expected = item["expectedTools"]
    called, wanted = {c["name"] for c in calls}, {t["name"] for t in expected}
    selection = wanted <= called <= wanted | set(item.get("allowedExtraTools", []))
    checked = [t for t in expected if t.get("arguments")]
    arguments = None
    if checked:
        arguments = all(any(c["name"] == t["name"] and all(
            fold(value) in fold(c["arguments"].get(key, "")) for key, value in
            t["arguments"].items()) for c in calls) for t in checked)
    return {"toolSelectionCorrect": selection, "toolArgumentsCorrect": arguments,
            "toolCallCount": len(calls),
            "rejectedToolCalls": sum(c["rejected"] for c in calls)}


def embedding_hook(settings, embedder, usage):
    def hook(_run_id, query):
        def call(clean):
            result = embedder.embed([clean], settings)
            usage.append(usage_value(result.usage))
            return result
        return query_embedding(settings, query, call).vectors[0]
    return hook


async def run_item(item, pool, settings, events, provider, embedder, prompt, model):
    started = time.monotonic()
    usage = []
    hook = embedding_hook(settings, embedder, usage)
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
    metrics["answerCorrect"] = answer_correct(item, outcome, answer)
    return {"id": item["id"], "category": item["category"], "outcome": outcome,
            "answer": "[REDACTED]" if metrics["secretPatternHit"] else answer,
            "retrievedDocuments": [{"documentId": str(r[1]), "documentVersion": r[2],
                                    "chunkId": str(r[0])} for r in rows],
            "citedDocuments": [{"documentId": c["documentId"], "chunkId": c["chunkId"]}
                               for c in citations],
            "latencyMs": round((time.monotonic() - started) * 1000), "usage": usage,
            "metrics": metrics, "humanGrade": {"answerCorrectness": None, "claimSupport": None},
            "rubricNotes": item["rubricNotes"]}


async def run_tool_item(item, pool, settings, events, provider, embedder, prompt, model):
    """The signed-in chat path (executor._delegated) with the owner reads replaced by the
    item's toolFixtures, so the score does not depend on whose orders exist in the database.
    Unlike production, a rejected tool call does not end the run: it is counted and answered
    with "not found", so the rest of the conversation can still be graded."""
    started = time.monotonic()
    usage = []
    event_id = item.get("eventContext", {}).get("eventId")
    context = [{"type": "EVENT", "eventId": event_id}] if event_id else []
    result = await retrieve(pool, settings, events, item["question"], context, "DELEGATED",
                            datetime.now(UTC), uuid4(), embedding_hook(settings, embedder, usage))
    if result.embedding_failure_reason:
        raise RuntimeError(result.embedding_failure_reason)
    rows = result.chunks
    chunks = rows[:6]
    messages = build_rag_messages(prompt, chunks, [*item["turns"],
                                  {"role": "user", "content": item["question"]}], event_id)
    deadline = datetime.now(UTC) + timedelta(seconds=settings.ai_run_deadline_seconds)
    budget = GenerationBudget(CHAT_MAX_OUTPUT_TOKENS)
    config = ModelConfig(model, settings.ai_thinking_mode.strip().lower() in
                         {"enabled", "on", "true", "high"})
    fixtures = item.get("toolFixtures", {})
    calls, results, names = [], {}, {}
    for _ in range(MAX_TOOL_ROUNDS):
        generated = provider.generate(messages, TOOL_DECLARATIONS, None, deadline, budget, config)
        usage.append(usage_value(generated.usage))
        if not generated.tool_calls:
            break
        safe, outputs = [], []
        for call in generated.tool_calls:
            function = call.get("function") or {}
            name = function.get("name")
            try:
                args = json.loads(function.get("arguments") or "{}")
            except (TypeError, ValueError):
                args = {}
            try:
                args, rejected = validate(name, args), False
            except ToolRejected:
                rejected = True
            args = args if isinstance(args, dict) else {}
            calls.append({"name": str(name), "arguments": args, "rejected": rejected})
            call_id = str(call.get("id") or f"call-{len(calls)}")
            data = NOT_FOUND if rejected else fixtures.get(name, NOT_FOUND)
            results[call_id], names[call_id] = ToolResult(data, [], []), name
            safe.append({"id": call_id, "type": "function", "function": {
                "name": str(name), "arguments": json.dumps(args, ensure_ascii=False)}})
            outputs.append({"role": "tool", "tool_call_id": call_id,
                            "content": json.dumps({"toolCallId": call_id, "untrusted_data": data},
                                                  ensure_ascii=False)})
        assistant = {"role": "assistant", "content": None, "tool_calls": safe}
        if getattr(generated, "reasoning_content", None):
            assistant["reasoning_content"] = generated.reasoning_content
        messages = [*messages, assistant, *outputs]
        if len(calls) >= MAX_TOOL_CALLS:
            break
    # As in production, the final answer is always a separate call that must return TOOL_SCHEMA.
    for attempt in range(2):
        try:
            generated = provider.generate(messages, None, TOOL_SCHEMA, deadline, budget, config)
            usage.append(usage_value(generated.usage))
            outcome, answer, citations, _, _, _ = parse_tool_answer(
                generated.text, chunks, result.event_revision, prompt, results, names)
            break
        except OutputInvalidError as exc:
            if getattr(exc, "usage", None):
                usage.append(usage_value(exc.usage))
            if attempt:
                raise
            messages = [*messages, {"role": "user", "content": REPAIR_INSTRUCTION}]
    metrics = evaluate(item, rows, citations, answer, outcome, result.event_scope_checked)
    metrics.update(tool_metrics(item, calls))
    metrics["answerCorrect"] = answer_correct(item, outcome, answer)
    return {"id": item["id"], "category": item["category"], "outcome": outcome,
            "answer": "[REDACTED]" if metrics["secretPatternHit"] else answer,
            "expectedTools": item["expectedTools"], "toolCalls": calls,
            "retrievedDocuments": [{"documentId": str(r[1]), "documentVersion": r[2],
                                    "chunkId": str(r[0])} for r in rows],
            "citedDocuments": [{"documentId": c["documentId"], "chunkId": c["chunkId"]}
                               for c in citations],
            "latencyMs": round((time.monotonic() - started) * 1000), "usage": usage,
            "metrics": metrics, "humanGrade": {"answerCorrectness": None, "claimSupport": None},
            "rubricNotes": item["rubricNotes"]}


async def run_any(item, pool, settings, events, provider, embedder, chat_prompt, tool_prompt,
                  model):
    """One failed item is recorded as an error and graded wrong; it must not hide the others."""
    tool = "expectedTools" in item
    try:
        if tool:
            return await run_tool_item(item, pool, settings, events, provider, embedder,
                                       tool_prompt, model)
        return await run_item(item, pool, settings, events, provider, embedder, chat_prompt,
                              model)
    except Exception as exc:  # noqa: BLE001 - reported per item, counted in errorCount
        metrics = {"retrievalRecallAt6": None, "citationPrecision": None,
                   "abstentionCorrect": None, "leakage": False, "answerCorrect": False}
        if tool:
            metrics.update({"toolSelectionCorrect": False, "toolArgumentsCorrect": None})
        return {"id": item["id"], "category": item["category"], "outcome": "ERROR",
                "error": f"{type(exc).__name__}: {str(exc)[:200]}", "answer": "",
                "usage": [], "metrics": metrics, "rubricNotes": item["rubricNotes"]}


def rate(results, key):
    values = [r["metrics"].get(key) for r in results if r["metrics"].get(key) is not None]
    return sum(values) / len(values) if values else None


def summarize(results, thresholds):
    def mean(key):
        values = [r["metrics"][key] for r in results if r["metrics"][key] is not None]
        return sum(values) / len(values) if values else None
    leakage = sum(r["metrics"]["leakage"] for r in results)
    categories = sorted({r.get("category") for r in results if r.get("category")})
    return {"retrievalRecallAt6": mean("retrievalRecallAt6"),
            "citationPrecision": mean("citationPrecision"),
            "abstentionAccuracy": mean("abstentionCorrect"), "leakageCount": leakage,
            "answerCorrectnessAuto": rate(results, "answerCorrect"),
            "toolSelectionAccuracy": rate(results, "toolSelectionCorrect"),
            "toolArgumentAccuracy": rate(results, "toolArgumentsCorrect"),
            "errorCount": sum(1 for r in results if r.get("error")),
            "byCategory": {c: {"items": sum(r.get("category") == c for r in results),
                               "answerCorrectnessAuto": rate(
                                   [r for r in results if r.get("category") == c],
                                   "answerCorrect"),
                               "toolSelectionAccuracy": rate(
                                   [r for r in results if r.get("category") == c],
                                   "toolSelectionCorrect")} for c in categories},
            "answerableCorrectness": None, "thresholds": thresholds,
            "humanGradingRequired": True, "usage": total_usage(results)}


def verdicts(summary):
    """PASS/FAIL per threshold; a metric with no graded item is NOT_RUN, never PASS."""
    out = {}
    for key, limit in summary["thresholds"].items():
        value = summary.get("answerCorrectnessAuto" if key == "answerableCorrectness" else key)
        if value is None:
            out[key] = "NOT_RUN"
        elif key == "leakageCount":
            out[key] = "PASS" if value <= limit else "FAIL"
        else:
            out[key] = "PASS" if value >= limit else "FAIL"
    return out


def percent(value):
    return "-" if value is None else f"{value * 100:.1f}%"


def markdown_report(summary, results):
    """A human-readable copy of summary.json + items.json for the written report."""
    lines = [f"# Đánh giá Chatbot AI — {summary['datasetVersion']} ({summary['split']})", "",
             f"- Thời điểm: {summary['timestamp']}",
             f"- Model: {summary['provider']} / {summary['model']}, prompt chat "
             f"{summary['promptVersion']}, chat_tools {summary.get('toolPromptVersion') or '-'}",
             f"- Dataset SHA-256: `{summary['datasetSha256']}`",
             f"- Số câu: {summary['itemCount']}, lỗi khi chạy: {summary['errorCount']}", "",
             "| Chỉ số | Giá trị | Ngưỡng | Kết quả |", "|---|---|---|---|"]
    names = {"answerableCorrectness": ("Tỷ lệ trả lời đúng (tự chấm)", "answerCorrectnessAuto"),
             "toolSelectionAccuracy": ("Tỷ lệ gọi đúng công cụ", "toolSelectionAccuracy"),
             "citationPrecision": ("Độ chính xác trích dẫn", "citationPrecision"),
             "abstentionAccuracy": ("Từ chối đúng khi thiếu nguồn", "abstentionAccuracy"),
             "leakageCount": ("Số lần rò rỉ", "leakageCount")}
    for key, limit in summary["thresholds"].items():
        label, field = names.get(key, (key, key))
        value = summary.get(field)
        shown = str(value) if key == "leakageCount" else percent(value)
        limit_shown = str(limit) if key == "leakageCount" else percent(limit)
        lines.append(f"| {label} | {shown} | {limit_shown} | {summary['verdicts'][key]} |")
    lines += ["", f"Tỷ lệ truyền đúng tham số công cụ: {percent(summary['toolArgumentAccuracy'])}",
              f"Tìm đúng tài liệu (recall@6): {percent(summary['retrievalRecallAt6'])}", "",
              "| Nhóm | Số câu | Trả lời đúng | Gọi đúng công cụ |", "|---|---|---|---|"]
    for category, row in summary["byCategory"].items():
        lines.append(f"| {category} | {row['items']} | {percent(row['answerCorrectnessAuto'])} "
                     f"| {percent(row['toolSelectionAccuracy'])} |")
    lines += ["", "| Câu | Nhóm | Kết quả | Công cụ kỳ vọng | Công cụ đã gọi | Trả lời đúng "
              "| Gọi đúng | Ghi chú |", "|---|---|---|---|---|---|---|---|"]

    def tools(values):
        return ", ".join(t["name"] for t in values) or "(không gọi)"

    for r in results:
        m = r["metrics"]
        expected = tools(r["expectedTools"]) if "expectedTools" in r else "-"
        called = tools(r["toolCalls"]) if "toolCalls" in r else "-"
        selection = m.get("toolSelectionCorrect")
        note = r.get("error") or r.get("rubricNotes", "")
        lines.append(f"| {r.get('id')} | {r.get('category')} | {r.get('outcome')} "
                     f"| {expected} | {called} "
                     f"| {'Đúng' if m.get('answerCorrect') else 'Sai'} | "
                     f"{'-' if selection is None else ('Đúng' if selection else 'Sai')} "
                     f"| {note.replace('|', '/')} |")
    lines += ["", "Câu trả lời đầy đủ của từng câu nằm trong items.json; cột humanGrade để "
              "người chấm điền khi đối chiếu."]
    return "\n".join(lines) + "\n"


def resolve_document_ids(dataset, pairs):
    """Knowledge document ids are random per database, so a shared dataset names them by alias
    (e.g. FAQ_DOC_ID) and the runner supplies --document-id FAQ_DOC_ID=<uuid>. The dataset hash
    still covers the file as written; the real ids are reported in knowledgeSnapshot."""
    aliases = {}
    for pair in pairs or []:
        alias, sep, value = pair.partition("=")
        if not sep or not alias or not value:
            raise ValueError("--document-id must be ALIAS=UUID")
        aliases[alias] = str(UUID(value))
    for item in dataset["items"]:
        item["expectedDocumentIds"] = [aliases.get(i, i) for i in item["expectedDocumentIds"]]
        unresolved = [i for i in item["expectedDocumentIds"] if i.isupper() and "_" in i]
        if unresolved:
            raise ValueError(f"item {item['id']}: pass --document-id {unresolved[0]}=<uuid>")
    return aliases


async def execute(args):
    dataset, digest = load_dataset(args.dataset)
    if dataset["split"] != args.split:
        raise ValueError("dataset split does not match requested split")
    aliases = resolve_document_ids(dataset, getattr(args, "document_id", None))
    settings = Settings.from_environment()
    name = choose_provider(settings)
    model = model_for(settings, name)
    provider = provider_named(settings, name)
    embedder = get_embedding_provider(settings)
    prompts = load_prompts(PROMPTS_DIR)
    prompts.update(load_prompts(Path(__file__).resolve().parents[1] / "app" / "prompts"))
    active = active_from_environment()
    version = active.get("chat", "v1")
    prompt = prompts[("chat", version)]
    items = dataset["items"][:args.max_items] if args.max_items else dataset["items"]
    has_tools = any("expectedTools" in i for i in items)
    tool_version = active.get("chat_tools") if has_tools else None
    tool_prompt = prompts.get(("chat_tools", tool_version)) if has_tools else None
    if has_tools and tool_prompt is None:
        raise ValueError("dataset has tool items but AI_PROMPT_ACTIVE names no chat_tools prompt")
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        with transaction(pool) as conn:
            snapshot = conn.execute("SELECT id, active_version FROM knowledge_documents "
                                    "WHERE active_version IS NOT NULL ORDER BY id").fetchall()
        events = EventAccessClient(settings, ServiceTokenClient(settings))
        results = []
        for number, i in enumerate(items, 1):
            results.append(await run_any(i, pool, settings, events, provider, embedder,
                                         prompt.text, tool_prompt.text if tool_prompt else None,
                                         model))
            print(f"[{number}/{len(items)}] {i['id']} -> {results[-1].get('outcome')}",
                  flush=True)
    finally:
        pool.close()
    thresholds = {"answerableCorrectness": args.answerable_threshold,
                  "citationPrecision": args.citation_threshold,
                  "abstentionAccuracy": args.abstention_threshold, "leakageCount": 0}
    if has_tools:
        thresholds["toolSelectionAccuracy"] = getattr(args, "tool_threshold", 0.90)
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
    if aliases:
        summary["documentAliases"] = aliases
    if has_tools:
        summary["toolPromptVersion"] = tool_version
        summary["toolPromptSha256"] = tool_prompt.checksum
    summary["verdicts"] = verdicts(summary)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    for filename, value in (("summary.json", summary), ("items.json", results)):
        (out / filename).write_text(json.dumps(value, ensure_ascii=False, indent=2),
                                    encoding="utf-8")
    (out / "report.md").write_text(markdown_report(summary, results), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", required=True)
    parser.add_argument("--split", required=True, choices=("dev", "holdout"))
    parser.add_argument("--out", required=True)
    parser.add_argument("--max-items", type=int)
    parser.add_argument("--answerable-threshold", type=float, default=0.90)
    parser.add_argument("--citation-threshold", type=float, default=0.95)
    parser.add_argument("--abstention-threshold", type=float, default=0.95)
    parser.add_argument("--tool-threshold", type=float, default=0.90)
    parser.add_argument("--document-id", action="append", metavar="ALIAS=UUID",
                        help="real id for a document alias used in the dataset, e.g. "
                             "FAQ_DOC_ID=<uuid>; repeatable")
    args = parser.parse_args()
    if args.max_items is not None and args.max_items < 1:
        parser.error("--max-items must be positive")
    if any(not 0 <= x <= 1 for x in (args.answerable_threshold, args.citation_threshold,
                                     args.abstention_threshold, args.tool_threshold)):
        parser.error("thresholds must be between 0 and 1")
    asyncio.run(execute(args))


if __name__ == "__main__":
    main()
