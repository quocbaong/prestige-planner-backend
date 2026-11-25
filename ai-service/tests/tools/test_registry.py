import pytest
from app.tools.redaction import project
from app.tools.registry import DECLARATIONS, ToolRejected, validate


def test_validation():
    assert len(DECLARATIONS) == 6
    for name, args in [("unknown", {}), ("getMyOrders", {"userId": "x"})]:
        with pytest.raises(ToolRejected):
            validate(name, args)


def test_mask():
    result = project("TICKET", {"transferredAt": "now", "recipientName": "A",
                                "recipientEmailMasked": "a***@example.com", "email": "secret"})
    assert result["recipientEmailMasked"] == "a***@example.com"
    assert "email" not in result
    result = project("TICKET", {"transferredAt": "now", "recipientEmailMasked": "full@example.com"})
    assert "recipientEmailMasked" not in result
    result = project("TICKET", {"recipientName": "A", "recipientEmailMasked": "a***@example.com"})
    assert "recipientName" not in result and "recipientEmailMasked" not in result


def test_nested_data_cannot_bypass_projection():
    with pytest.raises(ValueError):
        project("EVENT", {"title": {"content": "private"}})
    with pytest.raises(ValueError):
        project("ORDER", {"tickets": [{}] * 11})


def test_event_times_are_in_event_timezone():
    """Live DeepSeek read a UTC startAt as local time (7h off); give it local time directly."""
    result = project("EVENT", {"title": "CK", "timezone": "Asia/Ho_Chi_Minh",
                               "startAt": "2026-11-26T18:17:00Z",
                               "endAt": "2026-11-26T21:17:00Z",
                               "schedule": [{"title": "Mo man", "startAt": "2026-11-26T18:17:00Z",
                                             "endAt": "2026-11-26T19:00:00Z"}]})
    assert result["startAt"] == "2026-11-27T01:17:00+07:00"
    assert result["endAt"] == "2026-11-27T04:17:00+07:00"
    assert result["schedule"][0]["startAt"] == "2026-11-27T01:17:00+07:00"
    kept = project("EVENT", {"timezone": "Not/AZone", "startAt": "2026-11-26T18:17:00Z"})
    assert kept["startAt"] == "2026-11-26T18:17:00Z"


def test_status_labels_are_vietnamese_per_kind():
    assert project("EVENT", {"status": "COMPLETED"})["statusLabel"] == "Đã kết thúc"
    assert project("ORDER", {"status": "PENDING"})["statusLabel"] == "Chờ thanh toán"
    assert project("TICKET", {"status": "PENDING"})["statusLabel"] == "Chờ xác nhận"
    assert project("ORDER", {"status": "CONFIRMED", "tickets": [{"status": "USED"}]}
                   )["tickets"][0]["statusLabel"] == "Đã sử dụng"
    assert "statusLabel" not in project("TICKET", {"status": "SOMETHING_NEW"})
