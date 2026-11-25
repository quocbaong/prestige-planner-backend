"""The complete set of model-callable read tools."""
import re
from datetime import date


class ToolRejected(Exception):
    def __init__(self):
        super().__init__("Tool rejected")


ID = {"type": "string", "minLength": 1, "maxLength": 64,
      "pattern": "^[A-Za-z0-9-]{1,64}$"}
TEXT = {"type": "string", "minLength": 1, "maxLength": 100}
CURSOR = {"type": "string", "minLength": 1, "maxLength": 512}
LIMIT = {"type": "integer", "minimum": 1, "maximum": 10}
TIMEFRAME = {"type": "string", "enum": ["UPCOMING", "PAST", "ALL"]}
PAGE = {"cursor": CURSOR, "limit": LIMIT}
SPECS = {
    "searchEvents": ({"query": TEXT, "city": TEXT, "category": TEXT,
                      "fromDate": {"type": "string", "format": "date", "maxLength": 10},
                      **PAGE}, []),
    "getEventDetails": ({"eventId": ID}, ["eventId"]),
    "getMyOrders": ({"timeframe": TIMEFRAME, **PAGE}, []),
    "getOrderDetails": ({"orderId": ID}, ["orderId"]),
    "getMyTickets": ({"registrationId": ID, "eventId": ID, "timeframe": TIMEFRAME,
                       **PAGE}, []),
    "getTicketDetails": ({"ticketId": ID}, ["ticketId"]),
}
DECLARATIONS = [{"name": name, "description": "Read " + name,
                 "parameters": {"type": "object", "properties": props,
                                "required": required, "additionalProperties": False}}
                for name, (props, required) in SPECS.items()]


def validate(name, arguments):
    if not isinstance(name, str) or name not in SPECS or not isinstance(arguments, dict):
        raise ToolRejected()
    props, required = SPECS[name]
    if arguments.keys() - props.keys() or any(k not in arguments for k in required):
        raise ToolRejected()
    for key, value in arguments.items():
        spec = props[key]
        if spec["type"] == "integer":
            if type(value) is not int or not 1 <= value <= 10:
                raise ToolRejected()
        elif not isinstance(value, str) or not (spec.get("minLength", 1) <= len(value)
                                                <= spec.get("maxLength", 100)):
            raise ToolRejected()
        elif ("pattern" in spec and not re.fullmatch(spec["pattern"], value)) or (
                "enum" in spec and value not in spec["enum"]):
            raise ToolRejected()
        elif spec.get("format") == "date":
            try:
                if date.fromisoformat(value).isoformat() != value:
                    raise ValueError
            except ValueError:
                raise ToolRejected() from None
    return dict(arguments)
