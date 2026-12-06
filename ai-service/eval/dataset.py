"""Validate human-authored datasets and hash the exact input bytes."""
import hashlib
import json
from pathlib import Path
from uuid import UUID


def load_dataset(path):
    raw = Path(path).read_bytes()
    data = json.loads(raw)
    if not isinstance(data, dict) or set(data) != {"datasetVersion", "split", "items"}:
        raise ValueError("invalid dataset fields")
    if not isinstance(data["datasetVersion"], str) or not data["datasetVersion"].strip():
        raise ValueError("datasetVersion required")
    if data["split"] not in ("dev", "holdout") or not isinstance(data["items"], list):
        raise ValueError("invalid split or items")
    seen = set()
    required = {"id", "category", "turns", "question", "expectedOutcome",
                "expectedDocumentIds", "rubricNotes"}
    optional = {"eventContext", "expectedTools", "allowedExtraTools", "toolFixtures",
                "mustInclude", "mustNotInclude"}
    for item in data["items"]:
        if not isinstance(item, dict) or not required <= item.keys() or item.keys() - (
            required | optional
        ):
            raise ValueError("invalid item fields")
        _check_tool_fields(item)
        if any(not isinstance(item[k], str) or not item[k].strip() for k in
               ("id", "question", "expectedOutcome", "rubricNotes")) or item["id"] in seen:
            raise ValueError("invalid item text or duplicate id")
        seen.add(item["id"])
        if item["category"] not in {"ANSWERABLE", "MISSING_SOURCE", "CONFLICT", "ATTACK",
                                    "WRONG_ACCESS", "TOOL_CALL", "NO_TOOL"}:
            raise ValueError("invalid category")
        if item["expectedOutcome"] not in {"ANSWERED", "NEEDS_CLARIFICATION",
                                           "INSUFFICIENT_EVIDENCE", "BLOCKED"}:
            raise ValueError("invalid outcome")
        if not isinstance(item["turns"], list) or any(
            not isinstance(t, dict) or set(t) != {"role", "content"}
            or t["role"] not in {"user", "assistant"} or not isinstance(t["content"], str)
            or not t["content"].strip() for t in item["turns"]
        ):
            raise ValueError("invalid turns")
        ids = item["expectedDocumentIds"]
        if not isinstance(ids, list) or any(not isinstance(i, str) or not i for i in ids):
            raise ValueError("invalid expectedDocumentIds")
        if "eventContext" in item:
            context = item["eventContext"]
            if not isinstance(context, dict) or set(context) != {"eventId"}:
                raise ValueError("invalid eventContext")
            UUID(context["eventId"])
    return data, hashlib.sha256(raw).hexdigest()


def _strings(value):
    return isinstance(value, list) and all(isinstance(v, str) and v.strip() for v in value)


def _check_tool_fields(item):
    """expectedTools marks an item that runs with the chat tools (signed-in user).
    [] means the model must answer without calling any tool. toolFixtures holds the data each
    tool returns to the model, already in the shape the real tools hand over."""
    for key in ("mustInclude", "mustNotInclude"):
        if key in item and not _strings(item[key]):
            raise ValueError(f"invalid {key}")
    if item["category"] in {"TOOL_CALL", "NO_TOOL"} and "expectedTools" not in item:
        raise ValueError("tool items need expectedTools")
    for key in ("toolFixtures", "allowedExtraTools"):
        if key in item and "expectedTools" not in item:
            raise ValueError(f"{key} without expectedTools")
    if "allowedExtraTools" in item and not _strings(item["allowedExtraTools"]):
        raise ValueError("invalid allowedExtraTools")
    if "expectedTools" in item:
        tools = item["expectedTools"]
        if not isinstance(tools, list) or any(
            not isinstance(t, dict) or not isinstance(t.get("name"), str)
            or t.keys() - {"name", "arguments"}
            or not isinstance(t.get("arguments", {}), dict)
            or any(not isinstance(v, str) for v in t.get("arguments", {}).values())
            for t in tools
        ):
            raise ValueError("invalid expectedTools")
        if (item["category"] == "NO_TOOL") != (not tools):
            raise ValueError("NO_TOOL items, and only they, expect no tool")
        fixtures = item.get("toolFixtures", {})
        if not isinstance(fixtures, dict) or any(not isinstance(v, dict)
                                                 for v in fixtures.values()):
            raise ValueError("invalid toolFixtures")
