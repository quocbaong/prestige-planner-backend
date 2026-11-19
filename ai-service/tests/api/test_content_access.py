import asyncio
import json
import time
from types import SimpleNamespace
from uuid import uuid4

import httpx
import jwt
import pytest
from app.api import internal_content_access as access
from app.config import Settings
from app.core.errors import AiError
from app.main import create_app
from app.security.jwks import JwksCache, get_jwks
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient


def test_service_identity_and_scope(monkeypatch):
    monkeypatch.setenv('AUTH_ISSUER', 'issuer')
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(key.public_key()))
    jwk['kid'] = 'test'
    cache = JwksCache('https://auth/jwks', transport=httpx.MockTransport(
        lambda request: httpx.Response(200, json={'keys': [jwk]})))
    app = create_app(Settings())
    app.dependency_overrides[get_jwks] = lambda: cache
    client = TestClient(app)
    ref = {'owner': 'other', 'resourceType': 'other', 'resourceId': 'id',
           'revision': '1', 'accessScope': 'PUBLIC'}
    def call(subject, scope):
        token = jwt.encode({'iss': 'issuer', 'exp': time.time() + 300, 'typ': 'service',
                            'aud': 'ai-service', 'sub': subject, 'scope': scope}, key,
                           algorithm='RS256', headers={'kid': 'test'})
        return client.post('/internal/v1/content-access-checks', json={'refs': [ref]},
                           headers={'Authorization': 'Bearer ' + token})
    assert call('other-service', 'ai:content-access:check').status_code == 403
    assert call('chat-service', 'wrong').status_code == 403
    result = call('chat-service', 'ai:content-access:check').json()['results'][0]
    assert result['reasonCode'] == 'UNKNOWN'


def test_refs_fail_closed(monkeypatch):
    document, event = uuid4(), uuid4()
    states = {(str(document), '1'): {'deleted_at': None, 'scope': 'PLATFORM_PUBLIC',
                                    'approval_status': 'APPROVED'}}
    monkeypatch.setattr(access, 'document_states', lambda settings, ids: states)

    class Events:
        def __init__(self, *args):
            pass

        async def read_public(self, event_id):
            raise AiError('AI_PROVIDER_UNAVAILABLE', 503, 'Unavailable')

    monkeypatch.setattr(access, 'EventAccessClient', Events)
    refs = [access.Ref(owner='ai-service', resourceType='DOCUMENT', resourceId=str(document),
                       revision='1', accessScope='PUBLIC'),
            access.Ref(owner='event-service', resourceType='EVENT', resourceId=str(event),
                       revision='1', accessScope='PUBLIC')]
    request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(settings=object())))
    def call():
        return asyncio.run(access.check(access.Check(refs=refs), request,
                                        {'scope': 'ai:content-access:check'}))['results']
    assert [x['reasonCode'] for x in call()] == [None, 'UNKNOWN']
    states[(str(document), '1')]['approval_status'] = 'WITHDRAWN'
    assert call()[0]['reasonCode'] == 'WITHDRAWN'
    states[(str(document), '1')]['deleted_at'] = True
    assert call()[0]['reasonCode'] == 'DELETED'
    async def allowed(self, event_id):
        return SimpleNamespace(allowed=True)
    monkeypatch.setattr(Events, 'read_public', allowed)
    assert call()[1]['available'] is True
    async def denied(self, event_id):
        return SimpleNamespace(allowed=False)
    monkeypatch.setattr(Events, 'read_public', denied)
    assert call()[1]['reasonCode'] == 'FORBIDDEN'
    with pytest.raises(AiError) as error:
        asyncio.run(access.check(access.Check(refs=refs), request, {'scope': 'wrong'}))
    assert error.value.http_status == 403
