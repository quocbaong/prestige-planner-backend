"""Second projection of untrusted owner data."""
import re
from datetime import datetime
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

FIELDS = {
    "EVENT": {"id", "title", "category", "description", "schedule", "city", "venue",
              "startAt", "endAt", "timezone", "status"},
    "ORDER": {"id", "orderNumber", "eventId", "eventTitle", "status", "createdAt",
              "confirmedAt", "cancelledAt", "finalAmount", "currency", "quantity", "tickets"},
    "TICKET": {"id", "eventId", "eventTitle", "registrationId", "ticketTypeName", "status",
               "checkedInAt", "transferredAt", "recipientName", "recipientEmailMasked"},
}
# Tickets have no Event timezone of their own; the platform is Vietnam-only (VND, Vietnamese UI).
PLATFORM_ZONE = ZoneInfo("Asia/Ho_Chi_Minh")
# Vietnamese status labels for the model (same as the web/mobile cards); the code stays in "status".
STATUS_LABELS = {
    "EVENT": {"DRAFT": "Bản nháp", "PUBLISHED": "Đã công bố", "ON_SALE": "Đang mở bán",
              "SOLD_OUT": "Hết vé", "ONGOING": "Đang diễn ra", "COMPLETED": "Đã kết thúc",
              "CANCELLED": "Đã huỷ"},
    "ORDER": {"PENDING": "Chờ thanh toán", "CONFIRMED": "Đã xác nhận", "CANCELLED": "Đã huỷ",
              "REFUNDED": "Đã hoàn tiền"},
    "TICKET": {"PENDING": "Chờ xác nhận", "ACTIVE": "Còn hiệu lực", "USED": "Đã sử dụng",
               "CANCELLED": "Đã huỷ", "REFUNDED": "Đã hoàn tiền"},
}
DENIED = ("qr", "ticketcode", "paymenturl", "email", "name", "phone", "notes", "coupon")
EXCEPTIONS = {"ticketTypeName", "recipientName", "recipientEmailMasked"}


def _local(value, zone):
    """Owner times are UTC; models misread them as local, so hand over Event-local time."""
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).astimezone(zone).isoformat()
    except (AttributeError, TypeError, ValueError):
        return value


def _localize_event(result):
    try:
        zone = ZoneInfo(str(result.get("timezone")))
    except (ZoneInfoNotFoundError, ValueError):
        return
    for key in ("startAt", "endAt"):
        if isinstance(result.get(key), str):
            result[key] = _local(result[key], zone)
    for entry in result.get("schedule", []):
        for key in ("startAt", "endAt"):
            if isinstance(entry.get(key), str):
                entry[key] = _local(entry[key], zone)


def assert_safe(value):
    if isinstance(value, dict):
        for key, child in value.items():
            if key not in EXCEPTIONS and any(part in key.lower() for part in DENIED):
                raise ValueError("Unsafe output field")
            assert_safe(child)
    elif isinstance(value, list):
        for child in value:
            assert_safe(child)


def project(kind, value):
    if hasattr(value, "model_dump"):
        value = value.model_dump(mode="json", exclude_none=True)
    if not isinstance(value, dict):
        raise ValueError("Invalid owner result")
    result = {key: val for key, val in value.items() if key in FIELDS[kind]}
    if kind == "EVENT" and "schedule" in result:
        if not isinstance(result["schedule"], list) or len(result["schedule"]) > 10:
            raise ValueError("Invalid owner result")
        result["schedule"] = [{k: v for k, v in entry.items()
                               if k in {"title", "startAt", "endAt"}}
                              for entry in result["schedule"] if isinstance(entry, dict)]
    if kind == "ORDER" and "tickets" in result:
        if not isinstance(result["tickets"], list) or len(result["tickets"]) > 10:
            raise ValueError("Invalid owner result")
        result["tickets"] = [project("TICKET", item) for item in result["tickets"]]
    if kind == "TICKET":
        if not result.get("transferredAt"):
            for key in ("transferredAt", "recipientName", "recipientEmailMasked"):
                result.pop(key, None)
        elif not re.fullmatch(r"[^@\s]\*\*\*@[^@\s]+",
                              str(result.get("recipientEmailMasked", ""))):
            result.pop("recipientEmailMasked", None)
        for key in ("checkedInAt", "transferredAt"):
            if isinstance(result.get(key), str):
                result[key] = _local(result[key], PLATFORM_ZONE)
    for key, val in result.items():
        if key in {"schedule", "tickets"}:
            continue
        if val is not None and not isinstance(val, str | int | float | bool):
            raise ValueError("Invalid owner result")
    if kind == "EVENT":
        for entry in result.get("schedule", []):
            if any(not isinstance(val, str) for val in entry.values()):
                raise ValueError("Invalid owner result")
        _localize_event(result)
    label = STATUS_LABELS[kind].get(result.get("status"))
    if label:
        result["statusLabel"] = label
    assert_safe(result)
    return result
