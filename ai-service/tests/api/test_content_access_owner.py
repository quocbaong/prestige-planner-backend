import asyncio
from types import SimpleNamespace
from uuid import uuid4

import httpx
import pytest
from app.api import internal_content_access as access
from app.integrations.owner_reads import OwnerReadClient, OwnerUnavailable


def test_owner_decisions_and_public_refs(monkeypatch):
    order, ticket, document, event = (str(uuid4()) for _ in range(4))
    refs = [access.Ref(owner=owner, resourceType=kind, resourceId=resource,
                       revision='1', accessScope=scope)
            for owner, kind, resource, scope in (
                ('order-service', 'ORDER', order, 'OWNER'),
                ('ticket-service', 'TICKET', ticket, 'OWNER'),
                ('ai-service', 'DOCUMENT', document, 'PUBLIC'),
                ('event-service', 'EVENT', event, 'PUBLIC'))]
    monkeypatch.setattr(access, 'document_states', lambda *_: {
        (document, '1'): {'deleted_at': None, 'approval_status': 'APPROVED',
                          'scope': 'PLATFORM_PUBLIC'}})

    class Events:
        def __init__(self, *_):
            pass

        async def read_public(self, _):
            return SimpleNamespace(allowed=True)

    class Owners:
        def __init__(self, *_):
            pass

        async def check_ownership(self, owner, subject, ids):
            assert subject == 'viewer'
            if owner == 'ticket' and outage[0]:
                raise OwnerUnavailable()
            return {item: owner == 'order' for item in ids}

    monkeypatch.setattr(access, 'EventAccessClient', Events)
    monkeypatch.setattr(access, 'OwnerReadClient', Owners)
    request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(settings=object())))
    outage = [False]

    def check(subject=None):
        body = access.Check(refs=refs, subjectId=subject)
        return asyncio.run(access.check(body, request, {'scope': 'ai:content-access:check'}))

    result = check('viewer')['results']
    assert [item['reasonCode'] for item in result] == [None, 'FORBIDDEN', None, None]
    assert [item['available'] for item in result] == [True, False, True, True]
    outage[0] = True
    assert [item['reasonCode'] for item in check('viewer')['results']] == [
        None, 'UNKNOWN', None, None]
    missing = check()['results']
    assert [item['reasonCode'] for item in missing] == ['UNKNOWN', 'UNKNOWN', None, None]
    assert missing[2:] == result[2:]


@pytest.mark.parametrize('owner', ['order', 'ticket'])
def test_ownership_client_scoped_batch_and_invalid_response(owner):
    ids = [str(uuid4()), str(uuid4())]
    subject = str(uuid4())
    calls = []

    class Tokens:
        async def get_token(self, audience, scope):
            calls.append((audience, scope))
            return 'service-token'

    def handle(request):
        import json
        assert request.url.path == f'/api/v1/internal/ai-read/{owner}s/ownership-checks'
        assert request.headers['authorization'] == 'Bearer service-token'
        assert 'x-ai-execution-grant' not in request.headers
        assert json.loads(request.content) == {'subjectId': subject, 'ids': ids}
        return httpx.Response(200, json={'results': [
            {'id': ids[0], 'owned': True}, {'id': ids[1], 'owned': False}]})

    settings = SimpleNamespace(**{f'{owner}_internal_url': 'http://owner',
                                  f'{owner}_service_audience': f'{owner}-service'})
    client = OwnerReadClient(settings, Tokens(), httpx.MockTransport(handle))
    assert asyncio.run(client.check_ownership(owner, subject, ids)) == {
        ids[0]: True, ids[1]: False}
    assert calls == [(f'{owner}-service', f'{owner}:ai-ownership')]
    client.transport = httpx.MockTransport(lambda _: httpx.Response(200, json={'results': []}))
    with pytest.raises(OwnerUnavailable):
        asyncio.run(client.check_ownership(owner, subject, ids))


def test_owner_refs_are_deduplicated_and_batched(monkeypatch):
    ids = [str(uuid4()) for _ in range(51)]
    refs = [access.Ref(owner='order-service', resourceType='ORDER', resourceId=item,
                       revision='1', accessScope='OWNER') for item in ids]
    refs.append(refs[0])
    calls = []

    class Owners:
        def __init__(self, *_):
            pass

        async def check_ownership(self, owner, subject, batch):
            calls.append((owner, subject, batch))
            return dict.fromkeys(batch, True)

    monkeypatch.setattr(access, 'OwnerReadClient', Owners)
    request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(settings=object())))
    result = asyncio.run(access.check(access.Check(refs=refs, subjectId='viewer'), request,
                                      {'scope': 'ai:content-access:check'}))
    assert [len(call[2]) for call in calls] == [50, 1]
    assert all(call[:2] == ('order', 'viewer') for call in calls)
    assert all(item['available'] and item['reasonCode'] is None for item in result['results'])
