"""Validate owner rules and clear structured facts that the organizer did not supply."""

import json
import re
import unicodedata
from datetime import UTC, date, datetime, timedelta
from functools import lru_cache
from itertools import combinations
from zoneinfo import ZoneInfo

from app.copilot.schemas import (
    GENERATION_REQUEST,
    SHORT_DESCRIPTION_LIMIT,
    TEXT_ARTIFACT_MODELS,
    TITLE_LIMIT,
    ChecklistArtifact,
    EventDraftArtifact,
    GenerationInput,
    ModelOutput,
    ScheduleArtifact,
    ScheduleOverlapWarning,
    TimelineArtifact,
)

# Calendar dates support the ISO form and the numeric forms used in the supported locales.
_DATE = r"(?:\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}/\d{4})"
_CLOCK = r"\d{1,2}(?::\d{2}|h(?:\d{2})?)(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:\d{2})?"
_TEXT_DATE = r"\d{1,2}\s+tháng\s+\d{1,2}\s+năm\s+\d{4}"
_DATETIME = rf"{_DATE}[T ]{_CLOCK}"
_END_OF_TIME = r"(?![\w:+-])"
_DATE_PATTERN = re.compile(rf"(?<![\w/])(?:{_DATE}|{_TEXT_DATE})(?!\d|/)", re.I)
_CLOCK_PATTERN = re.compile(rf"(?<!\w){_CLOCK}{_END_OF_TIME}")
_DATETIME_PATTERN = re.compile(rf"(?<![\w/]){_DATETIME}{_END_OF_TIME}")
_RANGE = re.compile(
    rf"(?<![\w/])(?P<start>{_DATETIME})\s*(?:to|until|đến|through|[-–—])\s*"
    rf"(?P<end>{_DATETIME}){_END_OF_TIME}",
    re.IGNORECASE,
)
_SAME_DAY_RANGE = re.compile(
    rf"(?<![\w/])(?P<date>{_DATE})\s+(?:from\s+|từ\s+)?"
    rf"(?P<start>{_CLOCK})\s*(?:to|until|đến|through|[-–—])\s*"
    rf"(?P<end>{_CLOCK}){_END_OF_TIME}",
    re.IGNORECASE,
)
# One end of a written multi-day window: "08:00 thứ Sáu 22/01/2027", "8h ngày 22/01/2027" or
# "thứ Sáu 22/01/2027 lúc 08:00". The weekday name is decoration and never checked.
_WEEKDAY = r"(?:(?:thứ\s+(?:hai|ba|tư|năm|sáu|bảy|[2-7])|chủ\s+nhật)\s*,?\s*)?"
_DAY_END = (
    rf"(?:{_CLOCK}\s+(?:ngày\s+)?{_WEEKDAY}(?:ngày\s+)?{_DATE}"
    rf"|{_WEEKDAY}(?:ngày\s+)?{_DATE}\s*,?\s*(?:lúc\s+|at\s+)?{_CLOCK})"
)
_MULTI_DAY_RANGE = re.compile(
    rf"(?<![\w/])(?P<start>{_DAY_END})\s*(?:to|until|đến|through|[-–—])\s*"
    rf"(?P<end>{_DAY_END}){_END_OF_TIME}",
    re.IGNORECASE,
)
_BOUNDARIES = {
    "startDate": re.compile(
        rf"\b(?:startDate|starts?(?:\s+at)?|bắt đầu)\s*[:=]?\s*"
        rf"({_DATETIME}){_END_OF_TIME}", re.IGNORECASE
    ),
    "endDate": re.compile(
        rf"\b(?:endDate|ends?(?:\s+at)?|kết thúc)\s*[:=]?\s*"
        rf"({_DATETIME}){_END_OF_TIME}", re.IGNORECASE
    ),
}
_CLAUSE_BREAK = re.compile(r"(?<=[.!?])\s+|,\s+|[;\n]")
_NON_EVENT_TIMING = re.compile(
    r"\b(?:registrations?|sign[- ]?ups?|sales?|tickets?\s+(?:go\s+)?on\s+sale"
    r"|deadline|cut[- ]?off|check[- ]?in|đăng ký|mở bán|bán vé|hạn\s+(?:chót|đăng ký)|đón khách"
    r"|(?:sub[- ]?)?sessions?|tracks?|panels?|keynotes?|breakouts?|hands[- ]on\s+labs?"
    r"|(?:coffee|lunch)\s+breaks?|(?:opening|closing)\s+ceremon(?:y|ies)"
    r"|phiên|tiểu\s+ban|tọa\s+đàm|toạ\s+đàm|tiết\s+mục)\b",
    re.IGNORECASE,
)
_NON_EVENT_TIMING_VI = re.compile(
    r"(?:h\u1ea1n\s+(?:ch\u00f3t|\u0111\u0103ng\s+k\u00fd)|\u0111\u0103ng\s+k\u00fd|"
    r"m\u1edf\s+b\u00e1n|b\u00e1n\s+v\u00e9|\u0111\u00f3n\s+kh\u00e1ch|"
    r"check[- ]?in|phi\u00ean|ti\u1ec3u\s+ban|t\u1ecda\s+\u0111\u00e0m)", re.I,
)
_EVENT_TIMING = re.compile(
    r"\b(?:events?|workshops?|conferences?|festivals?|seminars?|webinars?|concerts?|meetups?"
    r"|sự kiện|hội nghị|hội thảo|lễ hội|buổi hòa nhạc|chương trình)\b",
    re.IGNORECASE,
)
_EVENT_REFERENCE = re.compile(
    r"\b(?:at|during|for|of|within|tại|trong|của)\s+(?:the\s+)?$", re.IGNORECASE,
)
_EXPLICIT_BOUNDARY = re.compile(
    rf"\b(?:startDate|endDate)\s*[:=]?\s*{_DATETIME}{_END_OF_TIME}", re.IGNORECASE,
)
_EVENT_DATE_LABEL = re.compile(
    rf"^\s*(?:ngày tổ chức|event date)\s*[:=]\s*{_DATE}", re.IGNORECASE,
)
_DATE_LABEL = re.compile(rf"^\s*(?:date|thời gian)\s*[:=]\s*{_DATE}", re.IGNORECASE)
_CONTINUED_TIMING = re.compile(
    rf"^\s*(?:starts?\b|ends?\b|bắt đầu\b|kết thúc\b|"
    rf"(?:(?:from|on|từ|vào(?:\s+ngày)?|ngày)\s+)?{_DATE})",
    re.IGNORECASE,
)
_ITEM_PATH = re.compile(r"^items\[(\d+)\]\.")
_CATEGORIES = {
    "MUSIC", "TECH", "FOOD", "ART", "BUSINESS", "SPORTS", "EDUCATION", "ENTERTAINMENT", "OTHER",
}
_FIELD_ALLOWLIST = {
    "title", "description", "category", "eventFormat", "venue", "address", "city",
    "startDate", "endDate", "registrationDeadline", "maxAttendees",
}
_TIMELINE_PROPOSAL = {
    "en-US": "Timeline times outside the supplied dates are proposed preparation times.",
    "vi-VN": "Các mốc thời gian ngoài những ngày đã cung cấp là đề xuất cho công tác chuẩn bị.",
}
_CHECKLIST_PROPOSAL = {
    "en-US": "Checklist due dates before the event day are proposed preparation deadlines.",
    "vi-VN": "Các hạn hoàn thành trước ngày sự kiện là đề xuất cho công tác chuẩn bị.",
}
_TECHNICAL = re.compile(
    r"\b(?:UTC|RFC\s*3339|ISO(?:\s*8601)?|resourceRef)\b"
    # IANA timezone names such as Asia/Ho_Chi_Minh; people read "giờ Việt Nam" instead.
    r"|\b(?:Africa|America|Antarctica|Asia|Atlantic|Australia|Europe|Indian|Pacific|Etc)/\w+",
    re.IGNORECASE,
)
_CJK = re.compile(
    r"[\u1100-\u11ff\u2e80-\u9fff\uac00-\ud7af\uf900-\ufaff\uff66-\uff9f"
    r"\U00020000-\U000323af]"
)
_MISSING_PATH = re.compile(
    r'items\[(?:\d+|clientItemId="(?:[^"\\]|\\.)*")\]\.'
    r'(?:startTime|endTime|resourceRef|dueAt|location|speaker|description|title|'
    r'clientItemId|sortOrder|assigneeSuggestion|category)'
)


@lru_cache(maxsize=1)
def _field_name_pattern():
    names = set()

    def collect(schema):
        if isinstance(schema, dict):
            names.update(schema.get("properties", {}))
            for value in schema.values():
                collect(value)
        elif isinstance(schema, list):
            for value in schema:
                collect(value)

    collect(GENERATION_REQUEST.json_schema())
    for model in TEXT_ARTIFACT_MODELS.values():
        collect(ModelOutput[model].model_json_schema())
    names.update(("formFacts", "eventFacts", "dueDate", "now"))
    return re.compile(r"\b(?:" + "|".join(re.escape(name) for name in sorted(names)) + r")\b")


def _prose_violations(output: ModelOutput, request: GenerationInput) -> list[str]:
    """Preserve machine-readable missing paths; check only user-facing prose."""
    field_names = _field_name_pattern()
    violations = []
    for field in ("assumptions", "missingFields", "warnings"):
        for value in getattr(output, field):
            if not isinstance(value, str):
                continue  # Typed warning codes are translated by the frontend.
            if field == "missingFields" and (
                value in _FIELD_ALLOWLIST or value in type(output.artifact).model_fields
                or _MISSING_PATH.fullmatch(value)
            ):
                continue
            text = unicodedata.normalize("NFKC", value)
            if (_TECHNICAL.search(text) or field_names.search(text)
                    or (request.locale == "vi-VN" and _CJK.search(text))):
                violations.append(f"{field}: use plain language in the requested locale without technical terms")
    return list(dict.fromkeys(violations))


def _calendar_date(value: str, locale: str) -> date:
    textual = re.fullmatch(r"(\d{1,2})\s+tháng\s+(\d{1,2})\s+năm\s+(\d{4})", value, re.I)
    if textual:
        day, month, year = map(int, textual.groups())
        return date(year, month, day)
    if "/" not in value:
        return date.fromisoformat(value)
    first, second, year = map(int, value.split("/"))
    month, day = (second, first) if locale == "vi-VN" else (first, second)
    return date(year, month, day)


def _instants(values, request: GenerationInput) -> set[datetime]:
    zone = ZoneInfo(request.timezone)
    instants = set()
    for value in values:
        if "T" in value:
            raw_date, clock = value.rsplit("T", maxsplit=1)
        else:
            raw_date, clock = value.rsplit(" ", maxsplit=1)
        clock = re.sub(r"^(\d{1,2})h(\d{2})?$", lambda m: f"{m[1]}:{m[2] or '00'}", clock)
        if re.match(r"^\d{1,2}:\d{2}", clock) and len(clock.split(":", 1)[0]) == 1:
            clock = "0" + clock
        try:
            instant = datetime.fromisoformat(f"{_calendar_date(raw_date, request.locale)}T{clock}")
        except ValueError:
            continue
        if instant.tzinfo is None:
            earlier, later = (instant.replace(tzinfo=zone, fold=fold) for fold in (0, 1))
            # A clock time during a daylight-saving transition needs an explicit offset.
            if earlier.utcoffset() != later.utcoffset():
                continue
            instant = earlier
        instants.add(instant.astimezone(UTC))
    return instants


def _calendar_dates(brief: str, request: GenerationInput) -> set[date]:
    dates = set()
    # Full timestamps contribute their local calendar date through _instants.
    for match in _DATE_PATTERN.finditer(_DATETIME_PATTERN.sub(" ", brief)):
        try:
            dates.add(_calendar_date(match[0], request.locale))
        except ValueError:
            continue
    return dates


def _has_event_subject(subject: str) -> bool:
    event = _EVENT_TIMING.search(subject)
    return event is not None and not _EVENT_REFERENCE.search(subject[:event.start()])


def _non_event_timing(subject: str) -> bool:
    return bool(_NON_EVENT_TIMING.search(subject) or _NON_EVENT_TIMING_VI.search(subject))


def _event_timing(brief: str) -> tuple[str, list[str]]:
    sentences = re.split(r"(?<=[.!?])\s+|[\n]+", brief)
    event_sentences = []
    for sentence in sentences:
        subject = _DATE_PATTERN.split(sentence, maxsplit=1)[0]
        event_sentences.append(_has_event_subject(subject) and not _non_event_timing(subject))
    eligible = list(event_sentences)
    active = False
    for index, sentence in enumerate(sentences):
        subject = _DATE_PATTERN.split(sentence, maxsplit=1)[0]
        if event_sentences[index]:
            active = True
        elif _non_event_timing(subject):
            active = False
        elif active and _CONTINUED_TIMING.match(sentence):
            eligible[index] = True
    first_event = next((index for index, is_event in enumerate(event_sentences) if is_event), None)
    if first_event is not None:
        prefix = []
        blocked = False
        for index in range(first_event - 1, -1, -1):
            subject = _DATE_PATTERN.split(sentences[index], maxsplit=1)[0]
            if _non_event_timing(subject):
                blocked = True
                break
            if _CONTINUED_TIMING.match(sentences[index]):
                prefix.append(index)
            else:
                break
        if not blocked:
            for index in prefix:
                eligible[index] = True
    dates = []
    boundaries = []
    for sentence_index, (sentence, event_named) in enumerate(zip(sentences, eligible, strict=True)):
        # The next sentence can continue an immediately preceding event sentence when it
        # explicitly describes the event being held/organized; later unrelated dates cannot.
        continuation = bool(
            sentence_index > 0 and eligible[sentence_index - 1]
            and re.match(r"\s*(?:tổ chức|diễn ra|held|hosted|takes place)\b", sentence, re.I)
        )
        sentence_subject = _DATE_PATTERN.split(sentence, maxsplit=1)[0]
        if _non_event_timing(sentence_subject) and not _has_event_subject(sentence_subject):
            continue
        for clause in _CLAUSE_BREAK.split(sentence):
            subject = _DATE_PATTERN.split(clause, maxsplit=1)[0]
            clause_event = _has_event_subject(subject) and not _non_event_timing(subject)
            explicit = [match[0] for match in _EXPLICIT_BOUNDARY.finditer(clause)]
            if explicit:
                boundaries.extend(explicit)
                dates.extend(explicit)
                continue
            if _non_event_timing(subject):
                continue
            if clause_event or event_named or continuation or _EVENT_DATE_LABEL.match(clause) or _DATE_LABEL.match(clause):
                boundaries.append(clause)
                dates.append(clause)
            elif _CONTINUED_TIMING.match(clause) and sentence_index > 0 and eligible[sentence_index - 1]:
                boundaries.append(clause)
                dates.append(clause)
    return "\n".join(dates), boundaries


def _bounds(
    event_timing: list[str], request: GenerationInput,
) -> tuple[datetime | None, datetime | None]:
    ranges = [match for clause in event_timing for match in _RANGE.finditer(clause)]
    same_day_ranges = [
        match for clause in event_timing for match in _SAME_DAY_RANGE.finditer(clause)
    ]
    extra_clock_bounds = {"startDate": [], "endDate": []}
    # Natural Vietnamese day-month wording and one-digit/hour-suffixed clocks are common in
    # organizer briefs but are not accepted by datetime.fromisoformat's input grammar.
    natural_date = r"(?:\d{1,2}/\d{1,2}/\d{4}|\d{4}-\d{2}-\d{2}|\d{1,2}\s+tháng\s+\d{1,2}\s+năm\s+\d{4})"
    natural_clock = r"\d{1,2}(?::\d{2}|h(?:\d{2})?)"
    clock_range_pattern = re.compile(
        rf"(?P<start>{natural_clock})\s*(?:đến|to|until|[-–—])\s*(?P<end>{natural_clock})",
        re.I,
    )
    date_pattern = re.compile(natural_date, re.I)
    for clause in event_timing:
        found_dates = list(date_pattern.finditer(clause))
        found_ranges = list(clock_range_pattern.finditer(clause))
        if len(found_dates) == 1 and len(found_ranges) == 1:
            day = found_dates[0].group(0)
            pair = found_ranges[0]
            extra_clock_bounds["startDate"].append(f"{day}T{pair['start']}")
            extra_clock_bounds["endDate"].append(f"{day}T{pair['end']}")
    for clause in event_timing:
        for match in _MULTI_DAY_RANGE.finditer(clause):
            for name, side in (("startDate", "start"), ("endDate", "end")):
                end_text = match[side]
                day = re.search(_DATE, end_text)[0]
                clock = _CLOCK_PATTERN.search(end_text.replace(day, " "))[0]
                extra_clock_bounds[name].append(f"{day}T{clock}")
    bounds = []
    for name, pattern in _BOUNDARIES.items():
        supplied = getattr(request.constraints, name, None)
        side = name.removesuffix("Date")
        candidates = _instants(
            [
                *extra_clock_bounds[name],
                *(value for clause in event_timing for value in pattern.findall(clause)),
                *(match[side] for match in ranges),
                *(f"{match['date']}T{match[side]}" for match in same_day_ranges),
            ],
            request,
        )
        bounds.append(supplied if supplied is not None else (
            next(iter(candidates)) if len(candidates) == 1 else None
        ))
    return bounds[0], bounds[1]


def _contains(source: str, value: str) -> bool:
    needle = " ".join(unicodedata.normalize("NFC", value).casefold().split())
    return bool(needle and re.search(rf"(?<!\w){re.escape(needle)}(?!\w)", source))


# "300 giáo viên", "khoảng 60 sinh viên", "50-60 người", "1.000 khách", "120 people", and
# "quy mô/tối đa/sức chứa 200". Speakers, days and sessions are never a capacity.
_CAPACITY_NOUNS = (
    r"người(?:\s+tham\s+(?:dự|gia))?|khách(?:\s+mời)?|sinh\s+viên|học\s+sinh|học\s+viên|"
    r"giáo\s+viên|giảng\s+viên|đại\s+biểu|thành\s+viên|phụ\s+huynh|nhân\s+viên|"
    r"vận\s+động\s+viên|bạn\s+trẻ|chỗ(?:\s+ngồi)?|attendees?|people|guests?|participants?|"
    r"students?|teachers?|delegates?|members?|seats?"
)
_COUNT = r"\d{1,3}(?:[.,]\d{3})+|\d+"
_CAPACITY = re.compile(
    rf"(?<![\w/.:,-])(?:(?:{_COUNT})\s*(?:-|–|đến|to)\s*)?(?P<n>{_COUNT})\s+(?:{_CAPACITY_NOUNS})\b"
    rf"|\b(?:quy\s+mô|tối\s+đa|sức\s+chứa|capacity|up\s+to)\s*(?:khoảng\s+|about\s+)?:?\s*"
    rf"(?P<cap>{_COUNT})\b",
    re.IGNORECASE,
)


def _brief_headcount(brief: str) -> int | None:
    """First headcount the organizer wrote (the frontend reads the same one into maxAttendees)."""
    for match in _CAPACITY.finditer(brief):
        value = int(re.sub(r"[.,]", "", match["n"] or match["cap"]))
        if value > 0:
            return value
    return None


def _event_format(brief: str) -> str | None:
    online = re.search(r"\b(?:trực\s+tuyến|online|livestream|webinar|"
                       r"qua\s+(?:zoom|google\s+meet|(?:microsoft\s+)?teams))\b", brief, re.I)
    offline = re.search(r"\b(?:trực\s+tiếp|offline|in[ -]person|"
                        r"(?:tổ\s+chức|diễn\s+ra|held|hosted)\s+"
                        r"(?:[^.!?;]{0,60}?\s+)?tại\s+[^\W\d_]|"
                        r"(?:workshop|hội\s+thảo|sự\s+kiện)\b[^.!?;]{0,100}?\btại\s+[^\W\d_]|"
                        r"(?:workshop|event|held|hosted)\s+at\s+[^\W\d_]|"
                        r"tại\s+(?:hội\s+trường|đại\s+học|trường|"
                        r"trung\s+tâm|khách\s+sạn|nhà\s+văn\s+hóa)\b)", brief, re.I)
    if bool(online) == bool(offline):
        return None
    return "ONLINE" if online else "OFFLINE"


def _clear(missing: list[str], item, field: str, path: str, value=None) -> None:
    setattr(item, field, value)
    if value is None and path not in missing:
        missing.append(path)
    elif value is not None:
        missing[:] = [entry for entry in missing if entry != path]


def _remove_present_fields(output: ModelOutput) -> None:
    artifact = output.artifact
    output.missingFields = [
        field for field in output.missingFields
        if not (hasattr(artifact, field) and (value := getattr(artifact, field)) is not None
                and (not isinstance(value, str) or value.strip()))
    ]


def _order(start: datetime | None, end: datetime | None, path: str) -> list[str]:
    if start is not None and end is not None and end <= start:
        return [f"{path}: end must be after start"]
    return []


def _owner_lengths(artifact) -> list[str]:
    violations = []
    for field, limit in (
        ("title", TITLE_LIMIT), ("shortDesc", SHORT_DESCRIPTION_LIMIT),
        ("venue", 300), ("city", 100),
    ):
        value = getattr(artifact, field, None)
        # Java String.length counts UTF-16 code units.
        if value is not None and len(value.encode("utf-16-le", errors="surrogatepass")) > 2 * limit:
            violations.append(f"{field}: exceeds the Event owner limit")
    return violations


def _overlap_warning(items) -> ScheduleOverlapWarning | None:
    overlapping = set()
    for first, second in combinations(items, 2):
        if first.startTime is None or first.endTime is None or second.startTime is None or second.endTime is None:
            continue
        if first.startTime < second.endTime and second.startTime < first.endTime:
            overlapping.update((first.clientItemId, second.clientItemId))
    if overlapping:
        return ScheduleOverlapWarning(
            code="SCHEDULE_OVERLAP",
            clientItemIds=[item.clientItemId for item in items if item.clientItemId in overlapping],
        )
    return None


def validate_artifact(output: ModelOutput, request: GenerationInput, *,
                      now: datetime | None = None, final_attempt: bool = False) -> list[str]:
    """Return safe violations. On success, the envelope contains only grounded structured facts."""
    artifact = output.artifact
    now = now if now is not None else datetime.now(UTC)
    brief = unicodedata.normalize(
        "NFC", "\n".join(filter(None, (request.brief, request.constraints.existingContent))),
    )
    source = " ".join(brief.casefold().split())
    # formFacts is opaque text: it grounds copy, but never supplies calendar dates.
    event_dates, event_timing = _event_timing(request.brief)
    start, end = _bounds(event_timing, request)
    violations = _order(start, end, "event window")
    if start is not None and start < now:
        violations.append("event window: start must not be before now")
    # Missing fields are stable form codes; move model-authored prose into suggestions.
    valid_missing = [value for value in output.missingFields
                     if value in _FIELD_ALLOWLIST and value != "registrationDeadline"]
    suggestions = list(getattr(output, "suggestions", []))
    for value in output.missingFields:
        if (value not in _FIELD_ALLOWLIST and isinstance(value, str) and value.strip()
                and not _ITEM_PATH.match(value)):
            suggestions.append(value.strip())
    output.missingFields = list(dict.fromkeys(valid_missing))
    output.suggestions = list(dict.fromkeys(suggestions))[:5]
    violations.extend(_prose_violations(output, request))
    if isinstance(artifact, ScheduleArtifact):
        output.missingFields = [
            value for value in output.missingFields
            if (value == "startDate" and start is None) or (value == "endDate" and end is None)
        ]
    violations.extend(_owner_lengths(artifact))

    if isinstance(artifact, EventDraftArtifact):
        artifact.tags = []
        _clear(output.missingFields, artifact, "eventFormat", "eventFormat", _event_format(request.brief))
        violations.extend(_order(artifact.startDate, artifact.endDate, "artifact"))
        if artifact.category is not None and artifact.category.upper() not in _CATEGORIES:
            violations.append("category: unknown Event category")
        if artifact.timezone != request.timezone:
            violations.append("timezone: must match the requested timezone")
        for name, boundary in (("startDate", start), ("endDate", end)):
            _clear(output.missingFields, artifact, name, name, boundary)
        deadline = None
        deadline_pattern = re.compile(
            r"(?:hạn\s+đăng\s+ký|registration\s+deadline)[^0-9]{0,20}"
            r"(?P<date>\d{1,2}/\d{1,2}/\d{4}|\d{4}-\d{2}-\d{2})", re.I,
        )
        deadline_pattern = re.compile(
            r"(?:h\u1ea1n\s+\u0111\u0103ng\s+k\u00fd|registration\s+deadline)[^0-9]{0,20}"
            r"(?P<date>\d{1,2}/\d{1,2}/\d{4}|\d{4}-\d{2}-\d{2})", re.I,
        )
        found = deadline_pattern.search(request.brief)
        if found:
            try:
                deadline_day = _calendar_date(found["date"], request.locale)
                deadline = datetime.combine(deadline_day, datetime.min.time(), ZoneInfo(request.timezone))
            except ValueError:
                deadline = None
        if deadline is not None and start is not None and deadline <= start:
            artifact.registrationDeadline = deadline
        else:
            artifact.registrationDeadline = None
        violations.extend(_order(artifact.startDate, artifact.endDate, "grounded artifact"))
        if (getattr(request.constraints, "maxAttendees", None) is not None
                or _brief_headcount(request.brief) is not None):
            output.missingFields = [field for field in output.missingFields if field != "maxAttendees"]
        for name in ("venue", "address", "city"):
            supplied = getattr(request.constraints, name, None)
            value = getattr(artifact, name)
            _clear(output.missingFields, artifact, name, name, supplied or (
                value if value and _contains(source, value) else None
            ))
        if artifact.eventFormat == "ONLINE":
            output.missingFields = [field for field in output.missingFields
                                    if field not in {"venue", "address", "city"}]
        _remove_present_fields(output)
        violations.extend(_owner_lengths(artifact))
        return list(dict.fromkeys(violations))

    if not isinstance(artifact, ScheduleArtifact | TimelineArtifact | ChecklistArtifact):
        _remove_present_fields(output)
        return violations

    schedule_dates = _calendar_dates(event_dates, request) if isinstance(artifact, ScheduleArtifact) else set()
    max_items = request.constraints.maxItems
    if max_items is not None and len(artifact.items) > max_items:
        violations.append("items: exceeds maxItems")
    ids = [item.clientItemId for item in artifact.items]
    if len(set(ids)) != len(ids):
        violations.append("items: clientItemId must be unique")

    zone = ZoneInfo(request.timezone)
    date_source = event_dates if isinstance(artifact, ScheduleArtifact) else request.brief
    dates = _calendar_dates(date_source, request)
    instants = _instants(_DATETIME_PATTERN.findall(date_source), request)
    dates.update(value.astimezone(zone).date() for value in (*instants, start, end) if value)

    def grounded(value: datetime) -> bool:
        return (value.astimezone(zone).date() in dates or (
            isinstance(artifact, ScheduleArtifact)
            and start is not None and end is not None and start <= value <= end
        ))

    original_missing = output.missingFields
    output.missingFields = [field for field in original_missing if not _ITEM_PATH.match(field)]
    retained = []
    for index, item in enumerate(artifact.items):
        path = f"items[{index}]"
        retained_path = f"items[{len(retained)}]"
        item_missing = [
            retained_path + field[len(path):]
            for field in original_missing if field.startswith(path + ".")
        ]
        violations.extend(f"{path}.{v}" for v in _owner_lengths(item))

        if isinstance(artifact, ScheduleArtifact):
            def clock_value(value):
                hour, minute = value.split(":")
                return int(hour) * 60 + int(minute)

            start_clock, end_clock = clock_value(item.startClock), clock_value(item.endClock)
            if end_clock <= start_clock:
                violations.append(f"{path}: endClock must be after startClock")
                continue
            if start is not None or schedule_dates:
                event_day = start.astimezone(zone).date() if start is not None else min(schedule_dates)
                day_start = datetime.combine(event_day + timedelta(days=item.dayOffset),
                                             datetime.min.time(), zone)
                item.startTime = day_start.replace(hour=start_clock // 60, minute=start_clock % 60)
                item.endTime = day_start.replace(hour=end_clock // 60, minute=end_clock % 60)
                if (item.endTime <= item.startTime or (start is not None and item.startTime < start)
                        or (end is not None and item.endTime > end)):
                    continue
            else:
                item.startTime = item.endTime = None
                clock_range = re.search(
                    r"(?P<a>\d{1,2}:\d{2})\s*(?:đến|to|until|[-–—])\s*(?P<b>\d{1,2}:\d{2})",
                    request.brief, re.I,
                )
                if clock_range and (start_clock < clock_value(clock_range["a"])
                                    or end_clock > clock_value(clock_range["b"])):
                    continue
            for name in ("location", "speaker"):
                value = getattr(item, name)
                if value and not _contains(source, value):
                    setattr(item, name, None)
            retained.append(item)
            continue

        time_fields = (("dueAt",) if isinstance(artifact, ChecklistArtifact) else
                       ("startTime", "endTime") if isinstance(artifact, TimelineArtifact) else ())
        past = [name for name in time_fields
                if getattr(item, name) is not None and getattr(item, name) < now]
        if past and not final_attempt:
            violations.extend(f"{path}.{name}: must not be before now" for name in past)
        if "startTime" in past:
            item_id = json.dumps(item.clientItemId, ensure_ascii=False)
            output.missingFields.append(f"items[clientItemId={item_id}].startTime")
            continue
        for name in past:
            _clear(item_missing, item, name, f"{retained_path}.{name}")

        if isinstance(artifact, ChecklistArtifact):
            due = item.dueAt
            if due is not None and start is not None and due > start:
                # Ask for a repair first; a late deadline never fails the whole checklist.
                if not final_attempt:
                    violations.append(f"{path}.dueAt: after event start")
                _clear(item_missing, item, "dueAt", f"{retained_path}.dueAt")
            elif due is not None and start is not None and not grounded(due):
                # Past times were cleared above, so this deadline lies between now and the start.
                assumption = _CHECKLIST_PROPOSAL[request.locale]
                if assumption not in output.assumptions:
                    output.assumptions.append(assumption)
            elif due is None or not grounded(due):
                _clear(item_missing, item, "dueAt", f"{retained_path}.dueAt")
        else:
            violations.extend(_order(item.startTime, item.endTime, path))
            proposed_times = False
            if isinstance(artifact, ScheduleArtifact):
                if ((start is not None and item.startTime < start)
                        or (end is not None and item.endTime > end)):
                    violations.append(f"{path}: outside event window")
                text_fields = ("location", "speaker")
                required_times = ("startTime", "endTime")
            else:
                if start is not None:
                    due = item.endTime or item.startTime
                    if max(item.startTime, due) > start:
                        # Ask for a repair first; a late milestone never fails the whole timeline.
                        if not final_attempt:
                            violations.append(f"{path}: due after event start")
                        continue
                    else:
                        proposed_times = not grounded(item.startTime) or not grounded(due)
                        assumption = _TIMELINE_PROPOSAL[request.locale]
                        if proposed_times and assumption not in output.assumptions:
                            output.assumptions.append(assumption)
                text_fields = ("resourceRef",)
                required_times = ("startTime",)
                if item.endTime is not None and not proposed_times and not grounded(item.endTime):
                    _clear(item_missing, item, "endTime", f"{retained_path}.endTime")
            for name in text_fields:
                value = getattr(item, name)
                if value and not _contains(source, value):
                    _clear(item_missing, item, name, f"{retained_path}.{name}")

            missing = [
                name for name in required_times
                if not proposed_times and not grounded(getattr(item, name))
            ]
            if missing:
                # Required times cannot be null on the wire, so withhold the incomplete item.
                item_id = json.dumps(item.clientItemId, ensure_ascii=False)
                output.missingFields.extend(
                    f"items[clientItemId={item_id}].{name}" for name in missing
                )
                continue
        retained.append(item)
        output.missingFields.extend(item_missing)

    artifact.items = retained
    if isinstance(artifact, ScheduleArtifact) and not artifact.items:
        violations.append("items: at least one valid schedule item is required")
    if isinstance(artifact, ScheduleArtifact) and not violations:
        warning = _overlap_warning(artifact.items)
        if warning is not None:
            output.warnings.append(warning)
    output.missingFields = [field for field in output.missingFields if field in _FIELD_ALLOWLIST]
    _remove_present_fields(output)
    output.suggestions = list(dict.fromkeys(output.suggestions))[:5]
    return violations
