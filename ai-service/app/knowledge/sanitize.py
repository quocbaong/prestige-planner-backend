"""Normalize untrusted Markdown and remove unneeded personal information."""

import html
import re
import unicodedata


class SensitiveContent(ValueError):
    """The source must not be sent to an embedding provider."""


_SENSITIVE = re.compile(
    r"(?ix)"
    r"-----BEGIN\s+(?:[A-Z]+\s+)*PRIVATE\s+KEY-----"
    r"|\beyJ[A-Za-z0-9_-]{5,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b"
    r"|\bBearer\s+[A-Za-z0-9._~+/-]{12,}"
    r"|\b(?:sk|pk|api)[-_][A-Za-z0-9_-]{16,}\b"
    r"|\bAIza[0-9A-Za-z_-]{30,}\b"
    r"|\b(?:qr|payment)[-_][A-Za-z0-9_-]{12,}\b"
    r"|\b000201[0-9A-Za-z]{20,}\b"
    r"|\b(?:api[_ -]?key|access[_ -]?token|secret|password|passwd|mật\s*khẩu|"
    r"qr[_ -]?(?:code|token|payment)|payment[_ -]?(?:token|url|link))\s*[:=]\s*\S+"
    r"|https?://\S*(?:payos|payment|checkout|thanhtoan)\S*"
)
_EMAIL = re.compile(r"(?i)\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b")
_PHONE = re.compile(r"(?<![\w\d])(?:\+84|0)(?:[ .()-]*\d){9,10}(?!\d)")
_SCRIPT = re.compile(r"(?is)<(script|style)\b[^>]*>.*?</\1\s*>")
_TAG = re.compile(r"(?s)<[^>]*>")


def sanitize(text: str) -> str:
    text = unicodedata.normalize("NFC", html.unescape(text))
    # Inspect before stripping markup so secrets in attributes also block ingestion.
    if _SENSITIVE.search(text):
        raise SensitiveContent("KNOWLEDGE_SENSITIVE_CONTENT")
    text = _TAG.sub("", _SCRIPT.sub("", text))
    text = _PHONE.sub("[PHONE]", _EMAIL.sub("[EMAIL]", text))
    return "\n".join(" ".join(line.split()) for line in text.splitlines()).strip()
