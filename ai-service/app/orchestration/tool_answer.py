"""Validate delegated answers against server-held evidence."""
import json

from app.knowledge.answer import OUTPUT_SCHEMA, parse_answer
from app.providers.errors import OutputInvalidError

TOOL_SCHEMA = {
    **OUTPUT_SCHEMA,
    "properties": {**OUTPUT_SCHEMA["properties"],
                   "usedToolCallIds": {"type": "array", "items": {"type": "string"}},
                   "usedResourceIds": {"type": "array", "items": {"type": "string"}}},
    "required": [*OUTPUT_SCHEMA["required"], "usedToolCallIds"],
}


def resolve_used(used, results, names):
    """Map each entry to this run's own call ids. A tool name (seen from live models instead of
    the id) stands for every successful call of that tool in this run; anything else is invalid."""
    resolved = []
    for entry in used:
        if not isinstance(entry, str):
            raise ValueError
        ids = [entry] if entry in results else [i for i, n in names.items() if n == entry]
        if not ids:
            raise ValueError
        resolved.extend(ids)
    return list(dict.fromkeys(resolved))


def parse_tool_answer(text, chunks, revision, prompt, results, names=None):
    try:
        value = json.loads(text)
        if (not isinstance(value, dict) or not set(TOOL_SCHEMA["required"]) <= set(value)
                or not set(value) <= set(TOOL_SCHEMA["properties"])):
            raise ValueError
        # Optional (chat_tools v1 never sends it): cards for only the resources the answer names.
        named = value.pop("usedResourceIds", None)
        if named is not None and (not isinstance(named, list)
                                  or not all(isinstance(i, str) for i in named)):
            raise ValueError
        used = value.pop("usedToolCallIds")
        if not isinstance(used, list):
            raise ValueError
        used = resolve_used(used, results, names or {})
        outcome = value["outcome"]
        if outcome == "ANSWERED" and used:
            value["outcome"] = "NEEDS_CLARIFICATION"
        _, answer, citations, refs, selected = parse_answer(
            json.dumps(value), chunks, revision, prompt)
        cards = []
        for call_id in used:
            item = results[call_id]
            cards.extend(card for card in item.cards
                         if named is None or card["resourceId"] in named)
            refs.extend(item.content_access_refs)
        unique_refs = []
        for ref in refs:
            if ref not in unique_refs:
                unique_refs.append(ref)
        return outcome, answer, citations, unique_refs, selected, cards[:10]
    except (ValueError, TypeError, KeyError):
        raise OutputInvalidError() from None
