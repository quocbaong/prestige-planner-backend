"""Deterministic conservative Markdown chunking."""

import re


def token_estimate(text: str) -> int:
    return len(text.encode("utf-8"))


def chunk(text: str, tokens: int = 600, overlap: int = 80) -> list[str]:
    if tokens <= 0 or overlap < 0 or overlap >= tokens:
        raise ValueError("invalid chunk limits")
    # Keep a Markdown heading and at least the first word of its paragraph together.
    words = []
    pending_heading = []
    for line in text.splitlines():
        if re.match(r"^#{1,6}\s", line):
            pending_heading.append(line.strip())
            continue
        line_words = re.findall(r"\S+", line)
        if pending_heading and line_words:
            words.append("\n".join(pending_heading) + "\n" + line_words.pop(0))
            pending_heading = []
        words.extend(line_words)
    words.extend(pending_heading)
    bounded = []
    for word in words:
        if token_estimate(word) <= tokens:
            bounded.append(word)
            continue
        piece = ""
        for char in word:
            if piece and token_estimate(piece + char) > tokens:
                bounded.append(piece)
                piece = ""
            piece += char
        if piece:
            bounded.append(piece)
    words = bounded
    result = []
    start = 0
    while start < len(words):
        end, size = start, 0
        while end < len(words):
            cost = token_estimate(words[end]) + (end > start)
            if end > start and size + cost > tokens:
                break
            size += cost
            end += 1
        result.append(" ".join(words[start:end]))
        if end == len(words):
            break
        next_start, size = end, 0
        while next_start > start + 1:
            cost = token_estimate(words[next_start - 1]) + (next_start < end)
            if size + cost > overlap:
                break
            size += cost
            next_start -= 1
        start = next_start
    return result
