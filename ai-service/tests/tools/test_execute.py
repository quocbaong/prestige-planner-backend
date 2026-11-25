import json
from datetime import UTC, datetime, timedelta
from pathlib import Path
from types import SimpleNamespace

import pytest
from app.integrations.auth_grants import AuthorizationRevoked
from app.integrations.owner_reads import OwnerAuthRejected, OwnerNotFound, OwnerUnavailable
from app.providers.errors import PermanentProviderError
from app.tools.execute import ToolExecutor
from app.tools.registry import ToolRejected


@pytest.mark.anyio
@pytest.mark.parametrize("name,args", [
    ("getMyOrders", {}), ("getTicketDetails", {"ticketId": "t"}),
    ("getEventDetails", {"eventId": "e"}),
])
async def test_grant_scope_matches_auth_contract(name, args):
    class Grants:
        async def issue(self, *request):
            self.request = request
            raise AuthorizationRevoked()

    class Audit:
        def record(self, *args):
            pass

    contract = json.loads((Path(__file__).parents[2] / "contracts" /
                           "auth-ai-delegation.openapi.json").read_text(encoding="utf-8"))
    rules = contract["components"]["schemas"]["GrantRequest"]["allOf"]
    scopes = {rule["if"]["properties"]["audience"]["const"]:
              rule["then"]["properties"]["scopes"]["items"]["const"] for rule in rules}
    grants = Grants()
    settings = SimpleNamespace(order_service_audience="order-service",
                               ticket_service_audience="ticket-service",
                               event_service_audience="event-service")
    executor = ToolExecutor(grants, None, Audit(), settings)
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1)
    with pytest.raises(PermanentProviderError):
        await executor.execute({"name": name, "arguments": args}, run,
                               datetime.now(UTC) + timedelta(seconds=20))
    assert grants.request[3] == [scopes[grants.request[2]]]


@pytest.mark.anyio
async def test_read_and_rejection():
    class Grants:
        async def issue(self, *args):
            self.args = args
            return object()

    class Owners:
        async def get_ticket(self, grant, resource_id):
            return {"id": resource_id, "registrationId": "order", "eventId": "event",
                    "ticketTypeName": "General", "status": "ACTIVE", "qrCodeToken": "secret"}

    class Audit:
        def __init__(self):
            self.rows = []

        def record(self, *args):
            self.rows.append(args)

    grants, audit = Grants(), Audit()
    executor = ToolExecutor(grants, Owners(), audit,
                            SimpleNamespace(ticket_service_audience="ticket-service"))
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1)
    deadline = datetime.now(UTC) + timedelta(seconds=20)
    with pytest.raises(ToolRejected):
        await executor.execute({"name": "getTicketDetails", "arguments": {
            "ticketId": "t", "userId": "other"}}, run, deadline)
    assert not hasattr(grants, "args")
    call = {"name": "getTicketDetails", "arguments": {"ticketId": "t"}}
    result = await executor.execute(call, run, deadline)
    assert grants.args[:4] == ("auth", "run", "ticket-service", ["ticket:read"])
    assert "qrCodeToken" not in result.model["item"]
    assert result.cards[0]["routeKey"] == "MY_TICKETS"
    assert "secret" not in str(audit.rows)

    async def revoked(*args):
        raise AuthorizationRevoked()

    grants.issue = revoked
    with pytest.raises(PermanentProviderError, match="AI_CONTEXT_REVOKED"):
        await executor.execute(call, run, deadline)


@pytest.mark.anyio
async def test_owner_results_and_failures():
    class Grants:
        async def issue(self, *args):
            self.calls.append(args)
            return object()

        def __init__(self):
            self.calls = []

    class Owners:
        async def search_orders(self, grant, args):
            assert args == {"timeframe": "ALL"}
            return {"items": [{"id": "o1", "eventTitle": "Event", "status": "CONFIRMED",
                               "tickets": [{"id": "t1", "registrationId": "o1",
                                            "ticketTypeName": "General", "status": "ACTIVE",
                                            "paymentUrl": "secret"}]}],
                    "hasMore": False, "nextCursor": None, "asOf": "2026-11-25T00:00:00Z"}

        async def get_order(self, grant, resource_id):
            raise self.failure()

        async def search_tickets(self, grant, args):
            assert args == {"registrationId": "o1"}
            return {"items": [{"id": "t1", "registrationId": "o1", "eventId": "e1",
                               "ticketTypeName": "General", "status": "ACTIVE",
                               "transferredAt": "2026-11-24T00:00:00Z",
                               "recipientName": "Bao", "recipientEmailMasked": "b***@gmail.com"}],
                    "hasMore": False, "nextCursor": None, "asOf": "2026-11-25T00:00:00Z"}

    class Audit:
        def record(self, *args):
            pass

    grants, owners = Grants(), Owners()
    executor = ToolExecutor(grants, owners, Audit(),
                            SimpleNamespace(order_service_audience="order-service",
                                            ticket_service_audience="ticket-service"))
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1)
    deadline = datetime.now(UTC) + timedelta(seconds=20)
    result = await executor.execute({"name": "getMyTickets", "arguments": {"timeframe": "ALL"}},
                                    run, deadline)
    assert result.cards[0]["routeKey"] == "MY_TICKETS"
    assert result.cards[0]["routeParams"] == {"registrationId": "o1", "ticketId": "t1"}
    # Live 2026-11-25: without the Event title the model could not match "CK 2315 ..." to a ticket,
    # and a UTC transferredAt was read as Vietnam time.
    assert result.model["items"][0]["eventTitle"] == "Event"
    assert result.cards[0]["title"] == "Event · General"
    assert result.model["items"][0]["transferredAt"] == "2026-11-24T07:00:00+07:00"
    assert result.model["items"][0]["recipientName"] == "Bao"
    assert result.model["items"][0]["recipientEmailMasked"] == "b***@gmail.com"
    # Live 2026-11-26: answers said "trạng thái: ACTIVE" and "tính đến 25/11" (a UTC asOf read as a
    # Vietnam date). The model gets a Vietnamese label and a local asOf; cards keep the owner code.
    assert result.model["items"][0]["status"] == "ACTIVE"
    assert result.model["items"][0]["statusLabel"] == "Còn hiệu lực"
    assert result.model["asOf"] == "2026-11-25T07:00:00+07:00"
    assert result.cards[0]["status"] == "ACTIVE"
    assert result.cards[0]["asOf"] == "2026-11-25T00:00:00Z"
    assert "secret" not in str(result)
    assert grants.calls[0][:4] == ("auth", "run", "order-service", ["order:read"])
    assert grants.calls[1][:4] == ("auth", "run", "ticket-service", ["ticket:read"])
    call = {"name": "getOrderDetails", "arguments": {"orderId": "o1"}}
    owners.failure = OwnerNotFound
    assert (await executor.execute(call, run, deadline)).model == {
        "message": "không tìm thấy hoặc không có quyền"}
    owners.failure = OwnerUnavailable
    assert (await executor.execute(call, run, deadline)).model == {"message": "chưa tra cứu được"}
    owners.failure = OwnerAuthRejected
    with pytest.raises(PermanentProviderError, match="AI_CONTEXT_REVOKED"):
        await executor.execute(call, run, deadline)


@pytest.mark.anyio
@pytest.mark.parametrize("per_order,order_more,ticket_more,expected_more", [
    (4, False, False, True), (2, True, False, True), (2, False, True, True),
    (2, False, False, False),
])
async def test_unfiltered_tickets_truncate_in_order_page_order(
        per_order, order_more, ticket_more, expected_more):
    class Grants:
        async def issue(self, *args):
            return object()

    class Owners:
        async def search_orders(self, grant, args):
            assert args == {"timeframe": "UPCOMING"}
            return {"items": [{"id": f"o{i}", "eventTitle": "Event", "status": "CONFIRMED"}
                              for i in range(3)],
                    "hasMore": order_more, "nextCursor": "order-cursor" if order_more else None,
                    "asOf": "2026-11-25T00:00:00Z"}

        async def search_tickets(self, grant, args):
            order_id = args["registrationId"]
            return {"items": [{"id": f"{order_id}-t{i}", "registrationId": order_id,
                               "ticketTypeName": "General", "status": "ACTIVE"}
                              for i in range(per_order)],
                    "hasMore": ticket_more and order_id == "o2"}

    class Audit:
        def record(self, *args):
            pass

    executor = ToolExecutor(Grants(), Owners(), Audit(),
                            SimpleNamespace(order_service_audience="order-service",
                                            ticket_service_audience="ticket-service"))
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1)
    call = {"name": "getMyTickets", "arguments": {"timeframe": "UPCOMING"}}
    result = await executor.execute(call, run, datetime.now(UTC) + timedelta(seconds=20))
    expected = [f"o{order}-t{i}" for order in range(3) for i in range(per_order)]
    assert [item["id"] for item in result.model["items"]] == expected[:10]
    assert result.model["hasMore"] is expected_more
    assert result.model["nextCursor"] is None


@pytest.mark.anyio
async def test_unfiltered_tickets_stop_at_incomplete_order_page():
    class Grants:
        async def issue(self, *args):
            return object()

    class Owners:
        async def search_orders(self, grant, args):
            return {"items": [{"id": "o1"}, {"id": "o2"}], "hasMore": False,
                    "asOf": "2026-11-25T00:00:00Z"}

        async def search_tickets(self, grant, args):
            assert args == {"registrationId": "o1"}
            return {"items": [{"id": "t1", "registrationId": "o1",
                               "ticketTypeName": "General", "status": "ACTIVE"}],
                    "hasMore": True}

    class Audit:
        def record(self, *args):
            pass

    executor = ToolExecutor(Grants(), Owners(), Audit(),
                            SimpleNamespace(order_service_audience="order-service",
                                            ticket_service_audience="ticket-service"))
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1)
    result = await executor.execute({"name": "getMyTickets", "arguments": {}}, run,
                                    datetime.now(UTC) + timedelta(seconds=20))
    assert [item["id"] for item in result.model["items"]] == ["t1"]
    assert result.model["hasMore"] is True
    assert result.model["nextCursor"] is None
