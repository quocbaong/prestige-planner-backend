from datetime import UTC, datetime

import httpx
import pytest
from app.config import Secret, Settings
from app.integrations.auth_grants import Grant
from app.integrations.owner_reads import OwnerNotFound, OwnerReadClient, OwnerUnavailable


class Tokens:
    async def get_token(self, audience, scope):
        assert (audience, scope) == ("ticket-service", "ticket:ai-read")
        return "service-secret"


def client(handler):
    return OwnerReadClient(Settings(ticket_internal_url="http://ticket"), Tokens(),
                           httpx.MockTransport(handler))


def grant():
    return Grant(Secret("grant-secret"), datetime.now(UTC))


@pytest.mark.anyio
async def test_headers_and_whitelist(caplog):
    payload = {"id": "t", "eventId": "e", "registrationId": "r", "ticketTypeName": "General",
               "status": "ACTIVE", "checkedInAt": None}
    def handler(request):
        assert request.headers["Authorization"] == "Bearer service-secret"
        assert request.headers["X-AI-Execution-Grant"] == "grant-secret"
        return httpx.Response(200, json=payload)
    subject = client(handler)
    assert (await subject.get_ticket(grant(), "t")).status == "ACTIVE"
    for field in ("ticketCode", "paymentUrl"):
        payload[field] = "private"
        with pytest.raises(OwnerUnavailable) as error:
            await subject.get_ticket(grant(), "t")
        assert "private" not in str(error.value)
        del payload[field]
    assert "grant-secret" not in caplog.text and "service-secret" not in caplog.text


@pytest.mark.anyio
async def test_size_status_and_timeout():
    with pytest.raises(OwnerUnavailable):
        subject = client(lambda request: httpx.Response(200, content=b" " * 16385))
        await subject.get_ticket(grant(), "t")
    messages = []
    for status in (403, 404):
        with pytest.raises(OwnerNotFound) as error:
            subject = client(lambda request, status=status: httpx.Response(status))
            await subject.get_ticket(grant(), "t")
        messages.append(str(error.value))
    assert messages[0] == messages[1]
    def timeout(request):
        raise httpx.ReadTimeout("grant-secret")
    with pytest.raises(OwnerUnavailable, match="^Owner unavailable$"):
        await client(timeout).get_ticket(grant(), "t")
