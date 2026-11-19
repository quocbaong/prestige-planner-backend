import base64

import pytest
from app.config import Secret, Settings
from app.core.errors import AiError
from app.knowledge.lifecycle import KnowledgeLifecycle
from app.knowledge.models import content, review_flags


def test_validation_and_review_flags():
    assert content(" title ", " text\r\n", "vi-VN", None, None)[1] == "text"
    with pytest.raises(AiError):
        content("x", "", "vi-VN", None, None)
    assert not review_flags("PENDING_REVIEW", "a", "b", "a", False)["canReview"]
    assert review_flags("PENDING_REVIEW", "a", "b", "a", True)["selfReviewException"]
    assert review_flags("PENDING_REVIEW", "a", "b", "c", False)["canReview"]


def test_private_creation_fails_before_database_access():
    service = KnowledgeLifecycle(None, Settings())
    with pytest.raises(AiError) as error:
        service.create_document(
            actor="a",
            key="k",
            title="x",
            text="x",
            locale="vi-VN",
            scope="EVENT_OWNER_ONLY",
            source_type="EVENT_FAQ",
            event_id="e",
        )
    assert error.value.code == "AI_KNOWLEDGE_ENCRYPTION_UNAVAILABLE"
    key = base64.b64encode(b"x" * 32).decode()
    assert KnowledgeLifecycle(
        None, Settings(ai_knowledge_encryption_key=Secret(key))
    ).cipher.available


def test_active_job_limit_rejects_without_enqueue(monkeypatch):
    from app.knowledge.repository import enqueue

    monkeypatch.setattr(
        "app.knowledge.repository.version", lambda *args: {"approval_status": "APPROVED"}
    )

    class Cursor:
        def __init__(self, row):
            self.row = row

        def fetchone(self):
            return self.row

    class Connection:
        def __init__(self):
            self.calls = 0

        def execute(self, query, params):
            self.calls += 1
            return Cursor(None if self.calls == 1 else (2,))

    conn = Connection()
    with pytest.raises(AiError) as error:
        enqueue(
            conn, {"id": "doc", "scope": "EVENT_PUBLIC", "event_id": "event"}, 1, "INDEX", "v1", 2
        )
    assert error.value.code == "AI_CONCURRENCY_LIMIT"
    assert conn.calls == 2
