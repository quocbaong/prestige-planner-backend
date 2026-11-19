"""Authenticated encryption for private knowledge source text."""

import base64
import binascii
import hashlib
import os

from cryptography.hazmat.primitives.ciphers.aead import AESGCM


def _decode_key(value: str) -> bytes | None:
    try:
        key = base64.b64decode(value, validate=True)
    except (ValueError, binascii.Error):
        return None
    return key if len(key) == 32 else None


def _key_id(key: bytes) -> bytes:
    return hashlib.sha256(key).digest()[:8]


def _aad(document_id: object, document_version: int, chunk_index: int | str) -> bytes:
    if chunk_index != "doc" and (not isinstance(chunk_index, int) or chunk_index < 0):
        raise ValueError("Invalid chunk index")
    return f"{document_id}:{document_version}:{chunk_index}".encode()


class KnowledgeCipher:
    def __init__(self, current_key: str = "", previous_keys: str = "") -> None:
        self._current = _decode_key(current_key)
        keys = [_decode_key(item.strip()) for item in previous_keys.split(",") if item.strip()]
        self._keys = {_key_id(key): key for key in keys if key is not None}
        if self._current is not None:
            self._keys[_key_id(self._current)] = self._current

    @property
    def available(self) -> bool:
        return self._current is not None

    def encrypt(
        self, text: str, document_id: object, document_version: int, chunk_index: int | str
    ) -> bytes:
        if self._current is None:
            raise ValueError("Knowledge encryption unavailable")
        nonce = os.urandom(12)
        ciphertext = AESGCM(self._current).encrypt(
            nonce, text.encode("utf-8"), _aad(document_id, document_version, chunk_index)
        )
        return b"\x01" + _key_id(self._current) + nonce + ciphertext

    def decrypt(
        self, blob: bytes, document_id: object, document_version: int, chunk_index: int | str
    ) -> str:
        if len(blob) < 37 or blob[0] != 1:
            raise ValueError("Invalid knowledge ciphertext")
        key = self._keys.get(blob[1:9])
        if key is None:
            raise ValueError("Unknown knowledge encryption key")
        return AESGCM(key).decrypt(
            blob[9:21], blob[21:], _aad(document_id, document_version, chunk_index)
        ).decode("utf-8")
