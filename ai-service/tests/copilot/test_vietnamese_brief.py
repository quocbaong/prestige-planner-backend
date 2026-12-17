"""Regression matrix of Vietnamese organizer briefs, independent of model availability."""

from datetime import UTC, datetime

import pytest
from app.copilot.brief import ticket_drafts
from app.copilot.schemas import (
    EventDraftArtifact,
    EventDraftRequest,
    ModelOutput,
    ScheduleArtifact,
    ScheduleRequest,
)
from app.copilot.validation import preview_brief, validate_artifact

BASE = {"locale": "vi-VN", "timezone": "Asia/Ho_Chi_Minh"}
NOW = datetime(2026, 1, 1, tzinfo=UTC)


def request(brief):
    return EventDraftRequest(type="EVENT_DRAFT", brief=brief, **BASE)


@pytest.mark.parametrize("subject", ["Sự kiện", "Workshop", "Gala", "Hội thảo"])
@pytest.mark.parametrize(
    "time",
    [
        "ngày 20/05/2030 từ 18h đến 21h",
        "ngày 20/05/2030, từ 18h đến 21h",
        "ngày 20/05/2030 bắt đầu lúc 18h và kết thúc lúc 21h",
        "từ 18 giờ đến 21 giờ ngày 20/05/2030",
        "18:00 – 21:00 ngày 20 tháng 5 năm 2030",
        "6 giờ tối đến 9 giờ tối ngày 20/05/2030",
        "ngày 20/05/2030, 18h00 - 21h00",
        "từ 18h00 tới 21h00 ngày 20/05/2030",
        "18h ngày 20/05/2030 đến 21h ngày 20/05/2030",
        "ngày 20/05/2030 bắt đầu lúc 18h, kết thúc lúc 21h",
    ],
)
@pytest.mark.parametrize(
    "place,mode",
    [
        ("Địa điểm: Hội trường A, 12 Nguyễn Huệ, Q.1, TP.HCM", "OFFLINE"),
        ("Địa chỉ: 22 đường Lê Lợi, Đà Nẵng", "OFFLINE"),
        ("Trực tuyến qua Zoom", "ONLINE"),
        ("", None),
    ],
)
def test_organizer_matrix(subject, time, place, mode):
    brief = f"{subject} {time}. {place}\nMở bán vé ngày 10/05/2030 từ 8h đến 9h."
    facts = preview_brief(request(brief))
    assert facts["eventFormat"] == mode
    assert facts["startDate"] == "2030-05-20T11:00:00+00:00"
    assert facts["endDate"] == "2030-05-20T14:00:00+00:00"
    if "Q.1" in place:
        assert facts["address"] == "12 Nguyễn Huệ, Q.1"
        assert facts["city"] == "TP.HCM"
        assert facts["venue"] == "Hội trường A"


def test_grounded_draft_replaces_hallucinated_tickets_and_fills_missing_place():
    req = request(
        "Địa điểm: Hội trường A, 12 Nguyễn Huệ, Q.1, TP.HCM. "
        "100 vé thường giá 150k, 50 vé VIP giá 300.000đ và 20 vé VVIP 500 nghìn."
    )
    out = ModelOutput[EventDraftArtifact](
        artifact={
            "title": "Gala",
            "description": "Gala",
            "shortDesc": "Gala",
            "tags": [],
            "timezone": req.timezone,
            "ticketTypes": [{"name": "free", "price": 0}],
        },
        missingFields=["venue", "city", "address"],
        assumptions=[],
        warnings=[],
    )
    assert not validate_artifact(out, req, now=NOW)
    assert not {"venue", "address", "city", "eventFormat"}.intersection(out.missingFields)
    assert [(t.name, t.price, t.totalQuantity) for t in out.artifact.ticketTypes] == [
        ("thường", 150000, 100),
        ("VIP", 300000, 50),
        ("VVIP", 500000, 20),
    ]


def test_ticket_unknown_is_not_free_and_per_person_is_not_per_order():
    tiers = ticket_drafts("100 vé thường và VIP. Mỗi người được mua tối đa 2 vé.")
    assert [(t.price, t.totalQuantity, t.maxPerOrder) for t in tiers] == [
        (None, 100, None),
        (None, None, None),
    ]
    assert ticket_drafts("Vé miễn phí")[0].price == 0
    assert ticket_drafts("Early Bird 99.000đ")[0].price == 99000
    assert ticket_drafts("Vé sinh viên 50 nghìn. Mỗi đơn tối đa 2 vé.")[0].maxPerOrder == 2
    assert not ticket_drafts("Workshop cho 100 sinh viên. Mở bán vé vào tháng tới.")


@pytest.mark.parametrize(
    "brief",
    [
        "Sự kiện ngày 20/05/2030, từ 18h đến 21h",
        "Sự kiện từ 18h đến 21h",
        "Sự kiện từ 18 giờ đến 21 giờ ngày 20/05/2030",
    ],
)
def test_morning_session_rejected(brief):
    req = ScheduleRequest(type="SCHEDULE", brief=brief, **BASE)
    out = ModelOutput[ScheduleArtifact](
        artifact={
            "items": [
                {
                    "clientItemId": "s",
                    "title": "Đón khách",
                    "startClock": "08:00",
                    "endClock": "09:00",
                    "sortOrder": 1,
                }
            ]
        },
        missingFields=[],
        assumptions=[],
        warnings=[],
    )
    assert validate_artifact(out, req, now=NOW)
    assert not out.artifact.items


def test_partial_and_conflicting_information():
    facts = preview_brief(request("Workshop từ 18h30 đến 21h30 tại Hội trường A có livestream"))
    assert facts["startClock"] == "18:30" and facts["endClock"] == "21:30"
    assert not facts["day"] and not facts["eventFormat"]
    facts = preview_brief(request("Gala ngày 20/05/2030 từ 22h đến 1h hôm sau"))
    assert facts["endDate"] == "2030-05-20T18:00:00+00:00"
    assert not preview_brief(request("Hạn đăng ký ngày 20/05/2030 từ 8h đến 9h"))["startDate"]


def test_separate_labels_and_district_named_tu_liem():
    facts = preview_brief(
        request(
            "Thời gian bắt đầu: 18h ngày 20/05/2030\nThời gian kết thúc: 21h ngày 20/05/2030\n"
            "Địa điểm: Trung tâm Hội nghị Quốc gia - 57 Phạm Hùng, Nam Từ Liêm, Hà Nội"
        )
    )
    assert facts["startDate"] == "2030-05-20T11:00:00+00:00"
    assert facts["endDate"] == "2030-05-20T14:00:00+00:00"
    assert facts["address"] == "57 Phạm Hùng, Nam Từ Liêm"
    assert facts["city"] == "Hà Nội"


def test_named_tickets_and_order_limits():
    tiers = ticket_drafts("Hạng vé Đồng hành giá 150000, 50 vé VIP giá 250k. Mỗi đơn tối đa 3 vé.")
    assert [(t.name, t.price, t.totalQuantity, t.maxPerOrder) for t in tiers] == [
        ("Đồng hành", 150000, None, 3),
        ("VIP", 250000, 50, 3),
    ]


@pytest.mark.parametrize(
    "brief,venue,address",
    [
        (
            "Sự kiện tại Hội trường A, Trường Đại học Công nghệ TP.HCM, 475A Điện Biên Phủ, "
            "Phường 25, Quận Bình Thạnh, TP.HCM.",
            "Hội trường A, Trường Đại học Công nghệ TP.HCM",
            "475A Điện Biên Phủ, Phường 25, Quận Bình Thạnh",
        ),
        (
            "Địa điểm là phòng B205 thuộc tòa nhà B, Trường Đại học Bách Khoa, 268 Lý Thường Kiệt, "
            "Quận 10, TP.HCM.",
            "phòng B205 thuộc tòa nhà B, Trường Đại học Bách Khoa",
            "268 Lý Thường Kiệt, Quận 10",
        ),
    ],
)
def test_qa_compound_venue(brief, venue, address):
    facts = preview_brief(request(brief))
    assert (facts["venue"], facts["address"], facts["city"]) == (venue, address, "TP.HCM")
    assert facts["eventFormat"] == "OFFLINE"


@pytest.mark.parametrize(
    "brief,expected",
    [
        (
            "Sự kiện từ 8 giờ 30 phút sáng đến 11 giờ 45 phút trưa ngày 20 tháng 5 năm 2030.",
            ("08:30", "11:45"),
        ),
        (
            "Sự kiện ngày 20/05/2030 vào buổi chiều, bắt đầu lúc 2h và kết thúc lúc 5h chiều.",
            ("14:00", "17:00"),
        ),
        ("Tổ chức workshop tại Hội trường A ngày 20/05/2030 bắt đầu lúc 18h.", ("18:00", None)),
    ],
)
def test_qa_local_periods_and_partial_times(brief, expected):
    facts = preview_brief(request(brief))
    assert (facts["startClock"], facts["endClock"]) == expected
    if expected[1] is None:
        assert facts["day"] == "2030-05-20"


def test_qa_ticket_limit_and_decimal_price():
    from app.copilot.validation import _brief_headcount

    text = "Có 50 vé VIP giá 1,5 triệu đồng. Mỗi người được mua tối đa 2 vé."
    (tier,) = ticket_drafts(text)
    assert (tier.price, tier.totalQuantity, tier.maxPerOrder) == (1500000, 50, None)
    assert _brief_headcount(text) is None
    assert _brief_headcount(text + " Sức chứa 500 người.") == 500
    assert (
        preview_brief(request("Workshop tại Hội trường A, đăng ký vé online."))["eventFormat"]
        == "OFFLINE"
    )


@pytest.mark.parametrize("midnight", ["00:00", "24:00", "23:59"])
def test_qa_overnight_schedule(midnight):
    req = ScheduleRequest(
        type="SCHEDULE",
        brief=("Workshop lập trình tại Hội trường A. Sự kiện diễn ra từ 22h ngày "
               "20/05/2030 đến 01h ngày 21/05/2030."),
        **BASE,
    )
    out = ModelOutput[ScheduleArtifact](
        artifact={
            "items": [
                {
                    "clientItemId": "end",
                    "title": "Kết thúc",
                    "startClock": "00:00",
                    "endClock": "01:00",
                    "dayOffset": 1,
                    "sortOrder": 2,
                },
                {
                    "clientItemId": "start",
                    "title": "Thực hành",
                    "startClock": "22:00",
                    "endClock": midnight,
                    "dayOffset": 0,
                    "sortOrder": 1,
                },
            ]
        },
        missingFields=[],
        assumptions=[],
        warnings=[],
    )
    assert not validate_artifact(out, req, now=NOW)
    first, last = out.artifact.items
    assert first.startTime.hour == 22 and last.endTime.day == 21 and last.endTime.hour == 1
    assert first.endTime <= last.startTime
    if midnight != "23:59":
        assert first.endTime == last.startTime


def test_qa_deadline_assumption_matches_stored_day():
    req = request("Sự kiện ngày 20/11/2030 từ 18h đến 21h. Hạn đăng ký ngày 18/11/2030.")
    out = ModelOutput[EventDraftArtifact](
        artifact={
            "title": "AI",
            "description": "AI",
            "shortDesc": "AI",
            "tags": [],
            "timezone": req.timezone,
        },
        missingFields=[],
        warnings=[],
        assumptions=["Hạn đăng ký đến hết ngày 18/11/2030."],
    )
    assert not validate_artifact(out, req, now=NOW)
    assert out.artifact.registrationDeadline.hour == 0
    assert "00:00 đầu ngày 18/11/2030" in out.assumptions[0]
    assert "hết ngày" not in str(out.assumptions)


@pytest.mark.parametrize("instruction", ["không có chữ", "không chèn chữ", "No text"])
def test_qa_banner_user_can_disable_all_posters(instruction):
    from app.providers.images.prompt import build_image_prompt

    for i in range(4):
        prompt = build_image_prompt(
            "Yêu cầu hình ảnh: " + instruction,
            scene="Music",
            poster={"headline": "CONCERT"} if i < 2 else None,
        )
        assert "Absolutely no text" in prompt
        assert "CONCERT" not in prompt


def test_invalid_schedule_refunds_daily_slot_but_preserves_burst_history():
    import sqlite3

    from app.copilot.service import _text_used

    db = sqlite3.connect(":memory:")
    db.executescript("""
        CREATE TABLE ai_copilot_text_quota(generation_id, requester_ref, day);
        CREATE TABLE generation_artifacts(id, type, status, error_code);
        INSERT INTO ai_copilot_text_quota VALUES (1,'a',1),(2,'a',1),(3,'a',1),(4,'a',1);
        INSERT INTO generation_artifacts VALUES
            (1,'SCHEDULE','RUNNING',NULL),
            (2,'SCHEDULE','SUCCEEDED',NULL),
            (3,'EVENT_DRAFT','FAILED','AI_OUTPUT_INVALID'),
            (4,'SCHEDULE','FAILED','AI_TIMEOUT');
    """)

    class Connection:
        def execute(self, query, params):
            return db.execute(query.replace("%s", "?"), params)

    try:
        assert _text_used(Connection(), "a", 1) == 4
        db.execute(
            "UPDATE generation_artifacts SET status='FAILED', "
            "error_code='AI_OUTPUT_INVALID' WHERE id=1"
        )
        assert _text_used(Connection(), "a", 1) == 3
        assert db.execute("SELECT count(*) FROM ai_copilot_text_quota").fetchone() == (4,)
    finally:
        db.close()
