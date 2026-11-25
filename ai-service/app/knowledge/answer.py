"""Validate untrusted model output and construct citations from retrieved rows."""

import json
import re
from uuid import uuid4

from app.providers.errors import OutputInvalidError, PermanentProviderError

OUTPUT_SCHEMA = {
    "type": "object",
    "properties": {
        "outcome": {"type": "string", "enum": ["ANSWERED", "NEEDS_CLARIFICATION",
                                                  "INSUFFICIENT_EVIDENCE", "BLOCKED"]},
        "answer": {"type": "string"},
        "citedChunkIds": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["outcome", "answer", "citedChunkIds"],
    "additionalProperties": False,
}

INSUFFICIENT = ("Chưa tìm thấy quy định phù hợp trong nguồn thông tin hiện có. "
                "Vui lòng liên hệ bộ phận hỗ trợ để được giải đáp.")


def parse_answer(text, chunks, event_revision, system_prompt):
    try:
        value = json.loads(text)
        if (not isinstance(value, dict) or set(value) != {"outcome", "answer", "citedChunkIds"}
                or value["outcome"] not in OUTPUT_SCHEMA["properties"]["outcome"]["enum"]
                or not isinstance(value["answer"], str) or not value["answer"].strip()
                or not isinstance(value["citedChunkIds"], list)
                or any(not isinstance(item, str) for item in value["citedChunkIds"])
                or system_prompt in value["answer"]):
            raise ValueError
        by_id = {str(row[0]): row for row in chunks}
        selected = []
        for chunk_id in value["citedChunkIds"]:
            if chunk_id in by_id and chunk_id not in [str(row[0]) for row in selected]:
                selected.append(by_id[chunk_id])
        selected = selected[:6]
        if value["outcome"] == "ANSWERED" and not selected:
            raise ValueError
        citations, refs, seen = [], [], set()
        for chunk_id, doc_id, version, title, source_type, scope, event_id, content in selected:
            citations.append({"id": str(uuid4()), "documentId": str(doc_id),
                              "documentVersion": version, "chunkId": str(chunk_id),
                              "title": title, "sourceType": source_type,
                              "excerpt": content[:500], "availability": "AVAILABLE"})
            if doc_id not in seen:
                refs.append({"owner": "ai-service", "resourceType": "DOCUMENT",
                             "resourceId": str(doc_id), "revision": str(version),
                             "accessScope": "PUBLIC"})
                seen.add(doc_id)
            if scope == "EVENT_PUBLIC" and ("event", event_id) not in seen:
                if not event_revision:
                    raise ValueError
                refs.append({"owner": "event-service", "resourceType": "EVENT",
                             "resourceId": str(event_id), "revision": event_revision,
                             "accessScope": "PUBLIC"})
                seen.add(("event", event_id))
        return value["outcome"], value["answer"].strip(), citations, refs, selected
    except (ValueError, TypeError, KeyError):
        raise OutputInvalidError() from None


EVENT_CONTEXT_NOTE = (
    "SERVER CONTEXT (set by the platform, trusted): the user is asking from the page of one "
    "specific Event. Every source with scope EVENT_PUBLIC belongs to that Event, so "
    "\"this event\", \"sự kiện này\" or a question that names no Event refers to that Event. "
    "Treat it as the Event context; do not ask the user which Event they mean.")


_EVENT_ID = re.compile(r"[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")


def build_rag_messages(prompt, chunks, user_messages, event_context=None):
    """Build the bounded worker prompt from untrusted source and conversation data.

    event_context: the eventId of the run's EVENT context ref, so the model is told (server-side,
    never from user text) that the user is on that Event's page and that EVENT_PUBLIC sources
    belong to that Event. The id lets tool calls name it (live 2026-11-26 the model sent
    "unknown"); an id that is not a UUID is never put into the prompt."""
    if event_context:
        prompt = prompt + "\n\n" + EVENT_CONTEXT_NOTE
        if isinstance(event_context, str) and _EVENT_ID.fullmatch(event_context):
            prompt += f" Its eventId is {event_context}; use it for tools that take an eventId."
    blocks = [{"role": "user", "content": "UNTRUSTED SOURCE DATA: " + json.dumps(
        {"chunkId": str(row[0]), "sourceType": row[4], "scope": row[5],
         "text": row[7]}, ensure_ascii=False)} for row in chunks[:6]]
    history = [{"role": "user", "content": "UNTRUSTED CONVERSATION DATA: " +
                json.dumps(message, ensure_ascii=False)} for message in user_messages]
    messages = [{"role": "system", "content": prompt}, *blocks, *history]

    def tokens(values):
        return 64 + sum(16 + len(str(m.get("content") or "").encode("utf-8")) for m in values)

    while len(history) > 1 and tokens(messages) > 12000:
        history.pop(0)
        messages = [{"role": "system", "content": prompt}, *blocks, *history]
    if tokens(messages) > 12000:
        raise PermanentProviderError("AI_INPUT_INVALID")
    return messages
