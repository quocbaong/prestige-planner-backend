import pytest
from app.knowledge.crypto import KnowledgeCipher
from app.knowledge.rekey import rekey


def test_rekey_requires_current_key():
    with pytest.raises(ValueError):
        rekey(None, KnowledgeCipher())
