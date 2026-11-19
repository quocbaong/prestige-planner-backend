import base64

import pytest
from app.knowledge.crypto import KnowledgeCipher
from cryptography.exceptions import InvalidTag


def test_encryption_and_rotation():
    old = base64.b64encode(b"a" * 32).decode()
    new = base64.b64encode(b"b" * 32).decode()
    blob = KnowledgeCipher(old).encrypt("Vi?t Nam", "document", 1, "doc")
    cipher = KnowledgeCipher(new, old)
    assert cipher.available
    assert cipher.decrypt(blob, "document", 1, "doc") == "Vi?t Nam"
    with pytest.raises(ValueError):
        KnowledgeCipher(new).decrypt(blob, "document", 1, "doc")
    with pytest.raises(InvalidTag):
        cipher.decrypt(blob, "document", 2, "doc")
    with pytest.raises(InvalidTag):
        cipher.decrypt(blob[:-1] + bytes([blob[-1] ^ 1]), "document", 1, "doc")
    chunk = cipher.encrypt("chunk", "document", 2, 0)
    assert cipher.decrypt(chunk, "document", 2, 0) == "chunk"


@pytest.mark.parametrize("key", ["", "invalid", base64.b64encode(b"short").decode()])
def test_unavailable(key):
    cipher = KnowledgeCipher(key)
    assert not cipher.available
    with pytest.raises(ValueError):
        cipher.encrypt("text", "document", 1, "doc")
