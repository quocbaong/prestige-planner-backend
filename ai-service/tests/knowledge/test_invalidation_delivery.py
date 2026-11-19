import asyncio
import json
from datetime import UTC, datetime
from uuid import uuid4

import httpx
from app.knowledge.invalidation_delivery import InvalidationDelivery


def test_retry_uses_same_idempotency_key_until_ack():
    event_id = uuid4()
    calls = []

    class Tokens:
        async def get_token(self, audience, scope):
            assert (audience, scope) == ('chat-service', 'chat:content-invalidate')
            return 'token'

    class RecordingDelivery(InvalidationDelivery):
        def finish(self, row, status):
            calls.append(status)

    def handler(request):
        assert request.headers['idempotency-key'] == str(event_id)
        assert json.loads(request.content)['eventId'] == str(event_id)
        return httpx.Response(503 if not calls else 200)

    delivery = RecordingDelivery(None, Tokens(), 'http://chat',
                                    transport=httpx.MockTransport(handler))
    row = {'event_id': event_id, 'attempts': 1, 'created_at': datetime.now(UTC),
           'reason': 'WITHDRAWN', 'refs': []}
    asyncio.run(delivery.deliver(row))
    asyncio.run(delivery.deliver(row))
    assert calls == ['PENDING', 'DELIVERED']
