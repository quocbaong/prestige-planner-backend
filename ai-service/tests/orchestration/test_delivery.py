import asyncio
from contextlib import contextmanager
from uuid import uuid4

import httpx
import pytest
from app.orchestration.crypto import ResultCipher
from app.orchestration.delivery import Delivery


class Tokens:
    async def get_token(self, audience):
        assert audience == "chat-service"
        return "service-token"


class RecordingDelivery(Delivery):
    def finish(self, row, progress, status, *, error=None, ack=None):
        self.result = (status, error, ack)


@pytest.mark.parametrize("status,expected", [(200, "DELIVERED"), (409, "FAILED"),
                                             (401, "PENDING"), (503, "PENDING")])
def test_result_http_outcomes(status, expected):
    run_id, event_id = uuid4(), uuid4()
    message_id = str(uuid4())
    cipher = ResultCipher(bytes(range(32)))
    payload = {"eventId": str(event_id), "answer": "private answer"}
    row = {"event_id": event_id, "run_id": run_id, "attempts": 1,
           "encrypted_payload": cipher.encrypt(run_id, payload)}

    def handler(request):
        assert request.url.path == "/internal/v1/ai-results"
        assert request.headers["idempotency-key"] == str(event_id)
        assert request.headers["authorization"] == "Bearer service-token"
        assert b"private answer" in request.content
        return httpx.Response(status, json={"accepted": True, "deliveryStatus": "COMMITTED",
                                             "messageId": message_id})

    delivery = RecordingDelivery(None, cipher, Tokens(), "http://chat",
                                 transport=httpx.MockTransport(handler))
    asyncio.run(delivery.deliver(row))
    assert delivery.result[0] == expected
    if status == 200:
        assert delivery.result[2]["messageId"] == message_id


def test_progress_and_network_retry():
    event_id = uuid4()
    row = {"event_id": event_id, "attempts": 1, "payload": {"eventId": str(event_id)}}

    def handler(request):
        assert request.url.path == "/internal/v1/ai-progress"
        assert request.headers["idempotency-key"] == str(event_id)
        raise httpx.ConnectError("offline", request=request)

    delivery = RecordingDelivery(None, None, Tokens(), "http://chat",
                                 transport=httpx.MockTransport(handler))
    asyncio.run(delivery.deliver(row, True))
    assert delivery.result[:2] == ("PENDING", "DELIVERY_ERROR")


def test_claim_reserves_due_result_before_leaving_transaction(monkeypatch):
    event_id = uuid4()
    statements = []

    class Cursor:
        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def execute(self, sql, args=None):
            statements.append((sql, args))

        def fetchone(self):
            if "SELECT" in statements[-1][0]:
                return {"event_id": event_id, "attempts": 0}
            return {"attempts": 1}

    class Connection:
        def cursor(self, **kwargs):
            return Cursor()

    @contextmanager
    def transaction(pool):
        yield Connection()

    monkeypatch.setattr("app.orchestration.delivery.transaction", transaction)
    row = Delivery(None, None, Tokens(), "http://chat").claim()
    assert row["event_id"] == event_id and row["attempts"] == 1
    assert "FOR UPDATE SKIP LOCKED" in statements[1][0]
    assert "60 seconds" in statements[2][0]
