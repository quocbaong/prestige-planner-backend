import json
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest
from app.orchestration.executor import Executor
from app.providers.base import GenerationResult, Usage
from app.providers.errors import OutputInvalidError, PermanentProviderError
from app.tools.audit import digest
from app.tools.execute import ToolResult


def call(number, name="getMyOrders"):
    return {"id": f"call{number}", "type": "function", "function": {
        "name": name, "arguments": "{}"}}


class Context:
    async def checkpoint(self):
        pass

    async def complete(self, writer):
        self.result = writer(None)


class Audit:
    count = 0
    rows = []

    def __init__(self, *args):
        pass

    def count_for_run(self, run_id):
        return self.count

    def record(self, *args):
        self.rows.append(args)


@pytest.fixture(autouse=True)
def audit(monkeypatch):
    from app.orchestration import executor as module
    monkeypatch.setattr(module, "ToolAudit", Audit)
    monkeypatch.setattr(Audit, "count", 0)
    monkeypatch.setattr(Audit, "rows", [])


@pytest.mark.anyio
async def test_tool_rounds_caps_and_refs(monkeypatch):
    from app.orchestration import executor as module

    executed, captured = [], []
    card = {"type": "ORDER", "resourceId": "1", "title": "Event", "status": "CONFIRMED",
            "asOf": "2026-01-01", "routeKey": "ORDER_DETAILS",
            "routeParams": {"registrationId": "1"}}
    ref = {"owner": "order-service", "resourceType": "ORDER", "resourceId": "1",
           "revision": "2026-01-01", "accessScope": "OWNER"}

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, item, run, deadline):
            executed.append(item)
            return ToolResult({"items": []}, [card], [ref])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)
    rounds = [[call(i) for i in range(1, 4)], [call(i) for i in range(4, 8)], [call(8)]]

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        captured.append((messages, tools))
        if tools:
            return GenerationResult(None, rounds.pop(0), "tool_calls", Usage())
        return GenerationResult(json.dumps({"outcome": "ANSWERED", "answer": "ok",
                                           "citedChunkIds": [],
                                           "usedToolCallIds": ["call1"]}), [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda run, answer, outcome, citations, refs, selected, cards: (
        lambda conn: (answer, refs, cards))
    ctx = Context()
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    assert len(executed) == 6
    assert len(captured) == 3
    assert "tool limit reached" in json.dumps(captured[-1][0])
    assert ctx.result == ("ok", [ref], [card])


@pytest.mark.anyio
@pytest.mark.parametrize("named,expected",
                         [(["t2"], ["t2"]), (["unknown"], []), (None, ["t1", "t2"])])
async def test_cards_only_for_resources_the_answer_names(monkeypatch, named, expected):
    """Live 2026-11-25: asking about one Event showed a card for every ticket the tool returned."""
    from app.orchestration import executor as module

    def ticket(resource_id):
        return {"type": "TICKET", "resourceId": resource_id, "title": "Event · General",
                "status": "ACTIVE", "asOf": "2026-01-01", "routeKey": "MY_TICKETS",
                "routeParams": {"registrationId": "r1", "ticketId": resource_id}}

    refs = [{"owner": "ticket-service", "resourceType": "TICKET", "resourceId": i,
             "revision": "2026-01-01", "accessScope": "OWNER"} for i in ("t1", "t2")]

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, item, run, deadline):
            return ToolResult({"items": []}, [ticket("t1"), ticket("t2")], refs)

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)
    rounds = [[call(1, "getMyTickets")], []]
    answer = {"outcome": "ANSWERED", "answer": "ok", "citedChunkIds": [],
              "usedToolCallIds": ["call1"]}
    if named is not None:
        answer["usedResourceIds"] = named

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        if tools:
            return GenerationResult(None, rounds.pop(0), "tool_calls", Usage())
        return GenerationResult(json.dumps(answer), [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda run, answer, outcome, citations, refs, selected, cards: (
        lambda conn: (refs, cards))
    ctx = Context()
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    got_refs, cards = ctx.result
    assert [card["resourceId"] for card in cards] == expected
    assert got_refs == refs  # access checks still cover everything the model read


@pytest.mark.anyio
async def test_answer_may_cite_a_lookup_that_found_nothing(monkeypatch):
    """Live 2026-11-26 (AC-10): asking for another user's order gave getOrderDetails NOT_FOUND; the
    model cited that call and the run failed AI_OUTPUT_INVALID instead of saying "not found"."""
    from app.orchestration import executor as module

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, item, run, deadline):
            return ToolResult({"message": "không tìm thấy hoặc không có quyền"}, [], [])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)
    lookup = call(1, "getOrderDetails")
    lookup["function"]["arguments"] = json.dumps({"orderId": "8dc35621-other-users-order"})
    rounds = [[lookup], []]

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        if tools:
            return GenerationResult(None, rounds.pop(0), "tool_calls", Usage())
        return GenerationResult(json.dumps({"outcome": "NEEDS_CLARIFICATION",
                                            "answer": "Không tìm thấy đơn này.",
                                            "citedChunkIds": [], "usedToolCallIds": ["call1"],
                                            "usedResourceIds": []}), [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda run, answer, outcome, citations, refs, selected, cards: (
        lambda conn: (answer, cards))
    ctx = Context()
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    assert ctx.result == ("Không tìm thấy đơn này.", [])


@pytest.mark.anyio
async def test_tool_loop_uses_the_same_byte_budget_as_the_run(monkeypatch):
    """Live 2026-11-25: a normal Vietnamese chat failed AI_INPUT_INVALID at ~12 KB inside the tool
    loop although the run itself allows MAX_INPUT_TOKENS * 4 bytes."""
    from app.orchestration import executor as module

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, item, run, deadline):
            return ToolResult({"items": [{"title": "x" * 15000}]}, [], [])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)
    rounds = [[call(1, "getMyTickets")], []]

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        if tools:
            return GenerationResult(None, rounds.pop(0), "tool_calls", Usage())
        return GenerationResult(json.dumps({"outcome": "NEEDS_CLARIFICATION", "answer": "ok",
                                           "citedChunkIds": [], "usedToolCallIds": ["call1"]}),
                                [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda run, answer, outcome, citations, refs, selected, cards: (
        lambda conn: answer)
    ctx = Context()
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    assert ctx.result == "ok"


@pytest.mark.anyio
async def test_answer_naming_tools_instead_of_call_ids(monkeypatch):
    """Live DeepSeek (2026-11-25) put tool NAMES in usedToolCallIds; the answer must still land."""
    from app.orchestration import executor as module

    card = {"type": "TICKET", "resourceId": "t1", "title": "Event", "status": "ACTIVE",
            "asOf": "2026-01-01", "routeKey": "MY_TICKETS", "routeParams": {}}
    ref = {"owner": "ticket-service", "resourceType": "TICKET", "resourceId": "t1",
           "revision": "2026-01-01", "accessScope": "OWNER"}
    captured = []

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, item, run, deadline):
            return ToolResult({"items": []}, [card], [ref])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)
    rounds = [[call(1, "getMyTickets")], []]

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        captured.append(messages)
        if tools:
            return GenerationResult(None, rounds.pop(0), "tool_calls", Usage())
        return GenerationResult(json.dumps({"outcome": "ANSWERED", "answer": "2 tickets",
                                           "citedChunkIds": [],
                                           "usedToolCallIds": ["getMyTickets"]}),
                                [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda run, answer, outcome, citations, refs, selected, cards: (
        lambda conn: (answer, refs, cards))
    ctx = Context()
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    assert ctx.result == ("2 tickets", [ref], [card])
    tool_message = next(m for m in captured[-1] if m.get("role") == "tool")
    assert json.loads(tool_message["content"])["toolCallId"] == "call1"


@pytest.mark.anyio
@pytest.mark.parametrize("name,arguments", [("deleteOrder", "{}"),
                                           ("getMyOrders", '{"userId":"secret"}'),
                                           ("getMyOrders", "{}")])
async def test_rejected_or_revoked(monkeypatch, name, arguments):
    from app.orchestration import executor as module

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, *args):
            raise PermanentProviderError("AI_CONTEXT_REVOKED")

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)

    async def provider(*args, **kwargs):
        request = call(1, name)
        request["function"]["arguments"] = arguments
        return GenerationResult(None, [request], "tool_calls", Usage())

    ex._call = provider
    run = SimpleNamespace(id="run", execution_attempt=1,
                          deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    rejected = name == "deleteOrder" or arguments != "{}"
    expected = OutputInvalidError if rejected else PermanentProviderError
    with pytest.raises(expected):
        await ex._delegated(Context(), None, run, None, [], [], None, "prompt", None)
    if rejected:
        assert len(Audit.rows) == 1
        assert Audit.rows[0][:7] == ("run", 1, "REJECTED", digest({}), digest({}),
                                    "REJECTED", "TOOL_REJECTED")
        assert Audit.rows[0][7] >= 0


@pytest.mark.anyio
async def test_owner_projection_and_grant_never_reach_provider(monkeypatch, caplog):
    from app.orchestration import executor as module

    class Grants:
        def __init__(self, *args):
            pass

        async def issue(self, *args):
            return "grant-secret"

    class Owners:
        def __init__(self, *args):
            pass

        async def get_ticket(self, grant, resource_id):
            assert grant == "grant-secret"
            return {"id": resource_id, "eventId": "e1", "registrationId": "r1",
                    "ticketTypeName": "General", "status": "ACTIVE", "qr": "secret",
                    "ticketCode": "secret", "paymentUrl": "secret"}

    monkeypatch.setattr(module, "GrantClient", Grants)
    monkeypatch.setattr(module, "OwnerReadClient", Owners)
    monkeypatch.setattr(module, "ToolAudit", Audit)
    settings = SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6,
                               ticket_service_audience="ticket-service")
    ex = Executor(None, settings, None, None, None, None)
    captured = []

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        captured.append(json.dumps(messages))
        if number == 1:
            request = call(1, "getTicketDetails")
            request["function"]["arguments"] = json.dumps({"ticketId": "t1"})
            return GenerationResult(None, [request], "tool_calls", Usage())
        if tools:
            return GenerationResult("ready", [], "stop", Usage())
        return GenerationResult(json.dumps({"outcome": "ANSWERED", "answer": "ACTIVE",
                                           "citedChunkIds": [],
                                           "usedToolCallIds": ["call1"]}), [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda *args: lambda conn: args
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1,
                          deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(Context(), None, run, None, [], [], None, "prompt", None)
    for forbidden in ("qr", "ticketCode", "paymentUrl", "grant-secret"):
        assert forbidden not in str(captured)
        assert forbidden not in caplog.text


@pytest.mark.anyio
async def test_retry_uses_remaining_run_calls(monkeypatch):
    from app.orchestration import executor as module

    monkeypatch.setattr(Audit, "count", 4)
    executed, requests = [], []

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, item, run, deadline):
            executed.append(item)
            return ToolResult({"items": []}, [], [])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        requests.append(messages)
        if tools:
            return GenerationResult(None, [call(1), call(2), call(3)], "tool_calls", Usage())
        return GenerationResult(json.dumps({"outcome": "NEEDS_CLARIFICATION", "answer": "ok",
                                           "citedChunkIds": [], "usedToolCallIds": []}),
                                [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda *args: lambda conn: args
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(Context(), None, run, None, [], [], None, "prompt", None)
    assert len(executed) == 2
    assert "tool limit reached" in json.dumps(requests[-1])


@pytest.mark.anyio
@pytest.mark.parametrize("recorded,expected_rounds", [(0, 3), (6, 0)])
async def test_round_limit_and_exhausted_run(monkeypatch, recorded, expected_rounds):
    from app.orchestration import executor as module

    monkeypatch.setattr(Audit, "count", recorded)

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, *args):
            return ToolResult({"items": []}, [], [])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)
    rounds = []

    async def provider(job, run, provider, messages, number, output_schema=None, tools=None):
        if tools:
            rounds.append(number)
            return GenerationResult(None, [call(number)], "tool_calls", Usage())
        return GenerationResult(json.dumps({"outcome": "NEEDS_CLARIFICATION", "answer": "ok",
                                           "citedChunkIds": [], "usedToolCallIds": []}),
                                [], "stop", Usage())

    ex._call = provider
    ex._writer = lambda *args: lambda conn: args
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    await ex._delegated(Context(), None, run, None, [], [], None, "prompt", None)
    assert len(rounds) == expected_rounds


@pytest.mark.anyio
async def test_grant_revoked_between_calls(monkeypatch):
    from app.integrations.auth_grants import AuthorizationRevoked
    from app.orchestration import executor as module

    class Grants:
        def __init__(self, *args):
            self.calls = 0

        async def issue(self, *args):
            self.calls += 1
            if self.calls == 2:
                raise AuthorizationRevoked()
            return "grant-secret"

    class Owners:
        def __init__(self, *args):
            pass

        async def search_orders(self, grant, args):
            return {"items": [], "hasMore": False, "asOf": "2026-01-01"}

    monkeypatch.setattr(module, "GrantClient", Grants)
    monkeypatch.setattr(module, "OwnerReadClient", Owners)
    settings = SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6,
                               order_service_audience="order-service")
    ex = Executor(None, settings, None, None, None, None)

    async def provider(*args, **kwargs):
        return GenerationResult(None, [call(1), call(2)], "tool_calls", Usage())

    ex._call = provider
    ctx = Context()
    run = SimpleNamespace(id="run", authorization_ref="auth", execution_attempt=1,
                          deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    with pytest.raises(PermanentProviderError) as exc:
        await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    assert exc.value.code == "AI_CONTEXT_REVOKED"
    assert not hasattr(ctx, "result")


@pytest.mark.anyio
async def test_deadline_interrupts_tool_loop(monkeypatch):
    from app.jobs.worker import Interrupted
    from app.orchestration import executor as module

    class DeadlineContext(Context):
        checks = 0

        async def checkpoint(self):
            self.checks += 1
            if self.checks == 3:
                raise Interrupted("EXPIRED")

    class Tools:
        def __init__(self, *args):
            pass

        async def execute(self, *args):
            return ToolResult({"items": []}, [], [])

    monkeypatch.setattr(module, "ToolExecutor", Tools)
    ex = Executor(None, SimpleNamespace(ai_tool_max_rounds=3, ai_tool_max_calls=6),
                  None, None, None, None)

    async def provider(*args, **kwargs):
        return GenerationResult(None, [call(1), call(2)], "tool_calls", Usage())

    ex._call = provider
    ctx = DeadlineContext()
    run = SimpleNamespace(id="run", deadline_at=datetime.now(UTC) + timedelta(seconds=90))
    with pytest.raises(Interrupted, match="EXPIRED"):
        await ex._delegated(ctx, None, run, None, [], [], None, "prompt", None)
    assert not hasattr(ctx, "result")
