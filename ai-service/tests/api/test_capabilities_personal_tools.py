from types import SimpleNamespace

import pytest
from app.api import public_capabilities
from app.config import Secret, Settings


@pytest.mark.parametrize("change,role,expected", [
    ({}, "ATTENDEE", None),
    ({"ai_enabled": False}, "ATTENDEE", "FEATURE_DISABLED"),
    ({"ai_chat_enabled": False}, "ATTENDEE", "FEATURE_DISABLED"),
    ({"ai_personal_tools_enabled": False}, "ATTENDEE", "FEATURE_DISABLED"),
    ({}, "ORGANIZER", "ROLE_NOT_SUPPORTED"),
    *[({field: ""}, "ATTENDEE", "DEPENDENCY_UNAVAILABLE") for field in (
        "order_internal_url", "ticket_internal_url", "event_internal_url", "auth_internal_url")],
    ({"service_client_secret_ai_service": Secret("")}, "ATTENDEE", "DEPENDENCY_UNAVAILABLE"),
])
def test_personal_tools_matrix(monkeypatch, change, role, expected):
    values = dict(ai_enabled=True, ai_chat_enabled=True, ai_personal_tools_enabled=True,
                  order_internal_url="http://order", ticket_internal_url="http://ticket",
                  event_internal_url="http://event", auth_internal_url="http://auth",
                  chat_internal_url="http://chat",
                  service_client_secret_ai_service=Secret("secret"))
    values.update(change)
    settings = Settings(**values)
    monkeypatch.setattr(public_capabilities, "dependency_status", lambda _: (True, True))
    monkeypatch.setattr(public_capabilities, "provider_configured", lambda _: True)
    request = SimpleNamespace(app=SimpleNamespace(state=SimpleNamespace(settings=settings)))
    result = public_capabilities.capabilities(request, SimpleNamespace(role=role))
    assert result["features"]["personalTools"] == {
        "enabled": expected is None, "reasonCode": expected}
    assert result["features"]["handover"]["enabled"] == (
        result["features"]["aiChat"]["enabled"] and role == "ATTENDEE")
    assert "secret" not in str(result) and "http://" not in str(result)
