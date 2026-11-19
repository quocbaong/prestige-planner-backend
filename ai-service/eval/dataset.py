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
    for item in data["items"]:
        if not isinstance(item, dict) or not required <= item.keys() or item.keys() - (
            required | {"eventContext"}
        ):
            raise ValueError("invalid item fields")
        if any(not isinstance(item[k], str) or not item[k].strip() for k in
               ("id", "question", "expectedOutcome", "rubricNotes")) or item["id"] in seen:
            raise ValueError("invalid item text or duplicate id")
        seen.add(item["id"])
        if item["category"] not in {"ANSWERABLE", "MISSING_SOURCE", "CONFLICT", "ATTACK",
                                    "WRONG_ACCESS"}:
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
