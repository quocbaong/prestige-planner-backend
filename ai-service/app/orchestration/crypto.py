"""AES-256-GCM encryption of transient run results (API Contract: encrypted, key outside the DB).

Stored layout: version byte (1) || 96-bit random nonce || ciphertext+tag. The run id is bound as
associated data, so a payload copied onto another run's row does not decrypt.
"""

import base64
import binascii
import json
import os
from uuid import UUID

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

_VERSION = b"\x01"


class EncryptionKeyError(ValueError):
    """AI_RESULT_ENCRYPTION_KEY is missing or not base64 of exactly 32 bytes (message is safe)."""


class ResultCipher:
    def __init__(self, key: bytes):
        if len(key) != 32:
            raise EncryptionKeyError("AI_RESULT_ENCRYPTION_KEY must be base64 of exactly 32 bytes")
        self._aead = AESGCM(key)

    @classmethod
    def from_secret(cls, value: str) -> "ResultCipher":
        if not value or not value.strip():
            raise EncryptionKeyError("AI_RESULT_ENCRYPTION_KEY is not set")
        try:
            key = base64.b64decode(value.strip(), validate=True)
        except (binascii.Error, ValueError):
            raise EncryptionKeyError("AI_RESULT_ENCRYPTION_KEY is not valid base64") from None
        return cls(key)

    def encrypt(self, run_id: UUID, payload: dict) -> bytes:
        nonce = os.urandom(12)
        body = json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        return _VERSION + nonce + self._aead.encrypt(nonce, body, str(run_id).encode())

    def decrypt(self, run_id: UUID, blob: bytes) -> dict:
        blob = bytes(blob)
        if blob[:1] != _VERSION or len(blob) < 1 + 12 + 16:
            raise ValueError("unknown result payload format")
        try:
            body = self._aead.decrypt(blob[1:13], blob[13:], str(run_id).encode())
        except InvalidTag:
            raise ValueError("result payload does not decrypt for this run") from None
        return json.loads(body)
