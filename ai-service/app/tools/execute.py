"""Execute bounded, delegated reads without persisting their contents."""
import asyncio
import json
import re
import time
from dataclasses import dataclass
from datetime import UTC, datetime

from app.integrations.auth_grants import AuthorizationRevoked, AuthorizationUnavailable
from app.integrations.owner_reads import OwnerAuthRejected, OwnerNotFound, OwnerUnavailable
from app.providers.errors import PermanentProviderError, TransientProviderError
from app.tools.audit import digest
from app.tools.redaction import PLATFORM_ZONE, _local, assert_safe, project
from app.tools.registry import SPECS, ToolRejected, validate


@dataclass(frozen=True)
class ToolResult:
    model: dict
    cards: list[dict]
    content_access_refs: list[dict]


class ToolExecutor:
    def __init__(self, grants, owners, audit, settings):
        self.grants, self.owners, self.audit, self.settings = grants, owners, audit, settings

    async def execute(self, call, run, deadline):
        started = time.monotonic()
        name = call.get("name") if isinstance(call, dict) else None
        args = call.get("arguments") if isinstance(call, dict) else None
        safe_name = name if isinstance(name, str) and name in SPECS else "REJECTED"
        status, error, result = "REJECTED", None, None
        # Rejected arguments may contain arbitrary sensitive values; never persist them.
        arg_hash = digest({})
        try:
            args = validate(name, args)
            arg_hash = digest(args)
            status = "UNAVAILABLE"
            remaining = (deadline - datetime.now(UTC)).total_seconds()
            if remaining <= 0:
                raise AuthorizationUnavailable()
            async with asyncio.timeout(remaining):
                result = await self._read(name, args, run, deadline)
            status = "OK"
            return result
        except ToolRejected:
            error = "TOOL_REJECTED"
            raise
        except (AuthorizationRevoked, OwnerAuthRejected):
            status, error = "REVOKED", "AI_CONTEXT_REVOKED"
            raise PermanentProviderError(error) from None
        except (AuthorizationUnavailable, TimeoutError):
            status, error = "UNAVAILABLE", "AI_PROVIDER_UNAVAILABLE"
            raise TransientProviderError(error) from None
        except OwnerNotFound:
            status = "NOT_FOUND"
            result = ToolResult({"message": "không tìm thấy hoặc không có quyền"}, [], [])
            return result
        except (OwnerUnavailable, ValueError, TypeError, KeyError):
            status = "UNAVAILABLE"
            result = ToolResult({"message": "chưa tra cứu được"}, [], [])
            return result
        finally:
            self.audit.record(run.id, run.execution_attempt, safe_name, arg_hash,
                              digest(result.model if result else {}), status, error,
                              max(0, int((time.monotonic() - started) * 1000)))

    async def _read(self, name, args, run, deadline):
        if name in {"searchEvents", "getEventDetails"}:
            owner, kind = "event", "EVENT"
        elif name in {"getMyOrders", "getOrderDetails"} or (
                name == "getMyTickets" and not (args.get("registrationId") or args.get("eventId"))):
            owner, kind = "order", "ORDER"
        else:
            owner, kind = "ticket", "TICKET"
        audience = getattr(self.settings, f"{owner}_service_audience")
        grant = await self.grants.issue(run.authorization_ref, run.id, audience,
                                        [f"{owner}:read"], deadline)
        if name == "searchEvents":
            data = await self.owners.search_events(grant, args)
        elif name == "getEventDetails":
            data = await self.owners.get_event(grant, args["eventId"])
        elif name == "getMyOrders":
            data = await self.owners.search_orders(grant, args)
        elif name == "getOrderDetails":
            data = await self.owners.get_order(grant, args["orderId"])
        elif name == "getTicketDetails":
            data = await self.owners.get_ticket(grant, args["ticketId"])
        elif owner == "ticket":
            data = await self.owners.search_tickets(
                grant, {k: v for k, v in args.items() if k != "timeframe"})
        else:
            data = await self.owners.search_orders(grant, args)
        if hasattr(data, "model_dump"):
            data = data.model_dump(mode="json", exclude_none=True)
        if not isinstance(data, dict):
            raise ValueError
        page = name in {"searchEvents", "getMyOrders", "getMyTickets"}
        as_of = data.get("asOf") if page else datetime.now(UTC).isoformat()
        if not isinstance(as_of, str) or not as_of:
            raise ValueError
        if page:
            if (not isinstance(data.get("items"), list) or len(data["items"]) > 10
                    or not isinstance(data.get("hasMore"), bool)):
                raise ValueError
            if data.get("nextCursor") is not None and not isinstance(data["nextCursor"], str):
                raise ValueError
            items = [project(kind, item) for item in data["items"]]
            if name == "getMyTickets" and owner == "order":
                tickets = []
                more_tickets = data["hasMore"]
                for order in items:
                    ticket_grant = await self.grants.issue(
                        run.authorization_ref, run.id, self.settings.ticket_service_audience,
                        ["ticket:read"], deadline)
                    ticket_page = await self.owners.search_tickets(
                        ticket_grant, {"registrationId": order["id"]})
                    if hasattr(ticket_page, "model_dump"):
                        ticket_page = ticket_page.model_dump(mode="json", exclude_none=True)
                    if (not isinstance(ticket_page, dict)
                            or not isinstance(ticket_page.get("items"), list)
                            or len(ticket_page["items"]) > 10
                            or not isinstance(ticket_page.get("hasMore"), bool)):
                        raise ValueError
                    more_tickets = more_tickets or ticket_page["hasMore"]
                    for ticket in ticket_page["items"]:
                        projected = project("TICKET", ticket)
                        if projected.get("registrationId") != order["id"]:
                            raise ValueError
                        # Tickets carry no Event name; without it the model cannot match one.
                        if isinstance(order.get("eventTitle"), str):
                            projected["eventTitle"] = order["eventTitle"]
                        tickets.append(projected)
                    if ticket_page["hasMore"] or len(tickets) > 10:
                        break
                items = tickets
                more_tickets = more_tickets or len(items) > 10
                items = items[:10]
                kind = "TICKET"
            model = {"items": items,
                     "hasMore": more_tickets if name == "getMyTickets" and owner == "order"
                     else data["hasMore"],
                     "nextCursor": None if name == "getMyTickets" and owner == "order"
                     else data.get("nextCursor"), "asOf": _local(as_of, PLATFORM_ZONE)}
        else:
            items = [project(kind, data)]
            model = {"item": items[0], "asOf": _local(as_of, PLATFORM_ZONE)}
        cards, refs = [], []
        for item in items:
            self._add_resource(kind, item, as_of, cards, refs)
            if kind == "ORDER":
                for ticket in item.get("tickets", []):
                    self._add_resource("TICKET", ticket, as_of, [], refs)
        assert_safe(model)
        assert_safe(cards)
        assert_safe(refs)
        if len(json.dumps(model, ensure_ascii=False, separators=(",", ":")).encode()) > 16384:
            raise ValueError
        return ToolResult(model, cards, refs)

    @staticmethod
    def _add_resource(kind, item, as_of, cards, refs):
        def identifier(key):
            value = item.get(key)
            if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9-]{1,64}", value):
                raise ValueError
            return value
        resource_id = identifier("id")
        status = item.get("status")
        title_field = {"EVENT": "title", "ORDER": "eventTitle", "TICKET": "ticketTypeName"}[kind]
        title = item.get(title_field)
        if not isinstance(title, str) or not title or not isinstance(status, str) or not status:
            raise ValueError
        if kind == "TICKET" and isinstance(item.get("eventTitle"), str) and item["eventTitle"]:
            title = f"{item['eventTitle']} · {title}"
        if kind == "EVENT":
            route, params = "EVENT_DETAILS", {"eventId": resource_id}
        elif kind == "ORDER":
            route, params = "ORDER_DETAILS", {"registrationId": resource_id}
        else:
            route, params = "MY_TICKETS", {"registrationId": identifier("registrationId"),
                                           "ticketId": resource_id}
        cards.append({"type": kind, "resourceId": resource_id, "title": title[:255],
                      "status": status, "asOf": as_of, "routeKey": route, "routeParams": params})
        refs.append({"owner": kind.lower() + "-service", "resourceType": kind,
                     "resourceId": resource_id, "revision": as_of,
                     "accessScope": "PUBLIC" if kind == "EVENT" else "OWNER"})
