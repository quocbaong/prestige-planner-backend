from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from app.copilot.schemas import EventDraftRequest
from app.copilot.validation import _bounds, _event_timing


BRIEF = (
    "Workshop thực hành thiết kế UI/UX với Figma cho khoảng 60 sinh viên năm 3-4 ngành CNTT. "
    "Tổ chức trực tiếp tại Hội trường B, Đại học Bách Khoa, 268 Lý Thường Kiệt, Quận 10, "
    "TP.HCM, sáng thứ Bảy 16/01/2027 từ 8:00 đến 12:00. Hai diễn giả là designer đang "
    "làm việc tại công ty sản phẩm."
)


def grounded(text):
    request = EventDraftRequest.model_validate({
        "type": "EVENT_DRAFT", "brief": text, "locale": "vi-VN",
        "timezone": "Asia/Ho_Chi_Minh",
    })
    _, clauses = _event_timing(text)
    return _bounds(clauses, request)


@pytest.mark.parametrize("text", [
    BRIEF,
    "Workshop Figma ngày 16/01/2027 tại Hội trường B từ 8:00 đến 12:00.",
    "Workshop Figma ngày 16 tháng 1 năm 2027 từ 8:00 đến 12:00.",
    "Workshop Figma 16/01/2027 8h-12h tại Hội trường B.",
])
def test_grounded_calendar_date_and_clock_range(text):
    start, end = grounded(text)
    zone = ZoneInfo("Asia/Ho_Chi_Minh")
    assert start.astimezone(zone) == datetime(2027, 1, 16, 8, tzinfo=zone)
    assert end.astimezone(zone) == datetime(2027, 1, 16, 12, tzinfo=zone)


def test_two_day_event_range_is_grounded():
    start, end = grounded("Workshop Figma từ 16/01/2027 8:00 đến 17/01/2027 12:00.")
    assert start is not None and end is not None and end > start


@pytest.mark.parametrize("text", [
    "Workshop Figma sáng thứ Bảy.",
    "Workshop Figma vào cuối tháng 1.",
])
def test_vague_event_timing_stays_ungrounded(text):
    assert grounded(text) == (None, None)
