import asyncio
from types import SimpleNamespace
from uuid import uuid4

import pytest
from app.api import public_citations
from app.core.errors import AiError
from app.main import create_app
from app.security.user_auth import Principal, require_user
from fastapi.testclient import TestClient


def test_owner_and_withdrawal(monkeypatch):
    citation_id, document_id, chunk_id = uuid4(), uuid4(), uuid4()
    row = {'id': citation_id, 'document_id': document_id, 'document_version': 1,
           'chunk_id': chunk_id, 'title': 'Title', 'source_type': 'PLATFORM_FAQ',
           'content': 'x' * 600, 'deleted_at': None, 'approval_status': 'APPROVED',
           'current_scope': 'PLATFORM_PUBLIC'}

    class Cursor:
        def __enter__(self):
            return self

        def __exit__(self, *args):
            pass

        def execute(self, sql, params):
            self.owner = params[1]
            assert 'r.requester_ref=%s' in sql

        def fetchone(self):
            return row if self.owner == 'owner' else None

    class Pool:
        def open(self, **kwargs):
            pass

        def close(self):
            pass

        def connection(self):
            return self

        def cursor(self, **kwargs):
            return Cursor()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            pass

    monkeypatch.setattr(public_citations, 'create_pool', lambda settings: Pool())
    settings = SimpleNamespace(ai_enabled=True, ai_rag_enabled=True)
    request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(settings=settings)))

    def get(user):
        return asyncio.run(public_citations.citation(citation_id, request, Principal(user, None)))

    assert len(get('owner')['excerpt']) == 500
    with pytest.raises(AiError) as other:
        get('other')
    assert other.value.http_status == 404
    row['approval_status'] = 'WITHDRAWN'
    with pytest.raises(AiError) as withdrawn:
        get('owner')
    assert withdrawn.value.http_status == 410
    assert 'excerpt' not in vars(withdrawn.value)
    app = create_app()
    app.state.settings = settings
    app.dependency_overrides[require_user] = lambda: Principal('owner', None)
    response = TestClient(app).get(f'/api/v1/ai/citations/{citation_id}')
    assert response.status_code == 410
    assert set(response.json()) == {'code', 'message', 'correlationId', 'details'}
