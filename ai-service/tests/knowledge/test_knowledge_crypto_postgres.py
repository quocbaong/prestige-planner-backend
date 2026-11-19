import base64
from uuid import uuid4

import pytest
from app.config import Secret, Settings
from app.core.errors import AiError
from app.knowledge.crypto import KnowledgeCipher
from app.knowledge.lifecycle import KnowledgeLifecycle
from app.knowledge.rekey import rekey

from tests.knowledge.test_lifecycle_postgres import database  # noqa: F401


@pytest.mark.integration
def test_private_encryption_rotation_and_unavailable(database):  # noqa: F811
    old = base64.b64encode(b"o" * 32).decode()
    new = base64.b64encode(b"n" * 32).decode()
    settings = Settings(ai_knowledge_encryption_key=Secret(old), ai_embedding_index_version="v1")
    service = KnowledgeLifecycle(database, settings)
    event = uuid4()
    created = service.create_document(
        actor="owner",
        key="create",
        title="private",
        text="confidential text",
        locale="vi-VN",
        scope="EVENT_OWNER_ONLY",
        source_type="EVENT_FAQ",
        event_id=event,
        owner_ref="owner",
    )
    doc = created["id"]
    with database.connection() as conn:
        plain, blob = conn.execute(
            "SELECT text, text_ciphertext FROM knowledge_document_versions WHERE document_id=%s",
            (doc,),
        ).fetchone()
        assert plain is None and b"confidential text" not in bytes(blob)
        chunk = service.cipher.encrypt("secret chunk", doc, 1, 0)
        conn.execute(
            "INSERT INTO knowledge_chunks (id, document_id, document_version, scope, "
            "chunk_index, content_ciphertext, content_key_id, token_estimate, "
            "embedding_provider, embedding_model, embedding_dim, embedding_version) "
            "VALUES (%s,%s,1,'EVENT_OWNER_ONLY',0,%s,%s,1,'gemini','m',768,'v1')",
            (uuid4(), doc, chunk, chunk[1:9]),
        )
    missing = KnowledgeLifecycle(database, Settings())
    with pytest.raises(AiError) as err:
        missing.submit(
            actor="owner",
            key="submit",
            document_id=doc,
            document_version=1,
            expected_version=1,
            ownership_verified=True,
        )
    assert err.value.code == "AI_KNOWLEDGE_ENCRYPTION_UNAVAILABLE"
    cipher = KnowledgeCipher(new, old)
    assert rekey(database, cipher, 1) == {"versions": 1, "chunks": 1}
    assert rekey(database, cipher, 1) == {"versions": 0, "chunks": 0}
    with database.connection() as conn:
        version_blob = conn.execute(
            "SELECT text_ciphertext FROM knowledge_document_versions WHERE document_id=%s", (doc,)
        ).fetchone()[0]
        chunk_blob = conn.execute(
            "SELECT content_ciphertext FROM knowledge_chunks WHERE document_id=%s", (doc,)
        ).fetchone()[0]
    current = KnowledgeCipher(new)
    assert current.decrypt(bytes(version_blob), doc, 1, "doc") == "confidential text"
    assert current.decrypt(bytes(chunk_blob), doc, 1, 0) == "secret chunk"
    with pytest.raises(ValueError):
        KnowledgeCipher(old).decrypt(bytes(version_blob), doc, 1, "doc")

