"""Validate owner rules and clear structured facts that the organizer did not supply."""

import json
import re
import unicodedata
from datetime import UTC, date, datetime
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
_CLOCK = r"\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:\d{2})?"
_DATETIME = rf"{_DATE}[T ]{_CLOCK}"
_END_OF_TIME = r"(?![\w:+-])"
_DATE_PATTERN = re.compile(rf"(?<![\w/]){_DATE}(?!\d|/)")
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
_TIMELINE_PROPOSAL = {
    "en-US": "Timeline times outside the supplied dates are proposed preparation times.",
    "vi-VN": "Các mốc thời gian ngoài những ngày đã cung cấp là đề xuất cho công tác chuẩn bị.",
}
_CHECKLIST_PROPOSAL = {
    "en-US": "Checklist due dates before the event day are proposed preparation deadlines.",
    "vi-VN": "Các hạn hoàn thành trước ngày sự kiện là đề xuất cho công tác chuẩn bị.",
}
_TECHNICAL = re.compile(r"\b(?:UTC|RFC\s*3339|ISO(?:\s*8601)?|resourceRef)\b", re.IGNORECASE)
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
                value in type(output.artifact).model_fields or _MISSING_PATH.fullmatch(value)
            ):
                continue
            text = unicodedata.normalize("NFKC", value)
            if (_TECHNICAL.search(text) or field_names.search(text)
                    or (request.locale == "vi-VN" and _CJK.search(text))):
                violations.append(f"{field}: use plain language in the requested locale without technical terms")
    return list(dict.fromkeys(violations))


def _calendar_date(value: str, locale: str) -> date:
    if "/" not in value:
        return date.fromisoformat(value)
    first, second, year = map(int, value.split("/"))
    month, day = (second, first) if locale == "vi-VN" else (first, second)
    return date(year, month, day)


def _instants(values, request: GenerationInput) -> set[datetime]:
    zone = ZoneInfo(request.timezone)
    instants = set()
    for value in values:
        raw_date, clock = re.split(r"[T ]", value, maxsplit=1)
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


def _event_timing(brief: str) -> tuple[str, list[str]]:
    clauses = _CLAUSE_BREAK.split(brief)
    # A role mentioned after a timestamp doesn't change which subject owns the time.
    subjects = [_DATE_PATTERN.split(clause, maxsplit=1)[0] for clause in clauses]
    event_named = any(
        _has_event_subject(subject) and not _NON_EVENT_TIMING.search(subject)
        for subject in subjects
    )
    event_subject: bool | None = None
    dates = []
    boundaries = []
    for clause, subject in zip(clauses, subjects, strict=True):
        explicit = [match[0] for match in _EXPLICIT_BOUNDARY.finditer(clause)]
        if explicit:
            boundaries.extend(explicit)
            dates.extend(explicit)
            continue
        if _NON_EVENT_TIMING.search(subject):
            event_subject = False
            continue
        if (
            _has_event_subject(subject)
            or _EVENT_DATE_LABEL.match(clause)
            or (event_subject is not False and _DATE_LABEL.match(clause))
        ):
            event_subject = True
        elif not _CONTINUED_TIMING.match(clause):
            # A location or other undated detail can sit between the event and its timing.
            if _DATE_PATTERN.search(clause) or _CLOCK_PATTERN.search(clause):
                event_subject = False
            continue
        elif event_subject is False or (event_subject is None and not event_named):
            continue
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
    bounds = []
    for name, pattern in _BOUNDARIES.items():
        supplied = getattr(request.constraints, name, None)
        side = name.removesuffix("Date")
        candidates = _instants(
            [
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


def _clear(missing: list[str], item, field: str, path: str, value=None) -> None:
    setattr(item, field, value)
    if value is None and path not in missing:
        missing.append(path)
    elif value is not None:
        missing[:] = [entry for entry in missing if entry != path]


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
    violations.extend(_prose_violations(output, request))
    violations.extend(_owner_lengths(artifact))

    if isinstance(artifact, EventDraftArtifact):
        artifact.tags = []
        violations.extend(_order(artifact.startDate, artifact.endDate, "artifact"))
        if artifact.category is not None and artifact.category.upper() not in _CATEGORIES:
            violations.append("category: unknown Event category")
        if artifact.timezone != request.timezone:
            violations.append("timezone: must match the requested timezone")
        for name, boundary in (("startDate", start), ("endDate", end)):
            _clear(output.missingFields, artifact, name, name, boundary)
        violations.extend(_order(artifact.startDate, artifact.endDate, "grounded artifact"))
        for name in ("venue", "address", "city"):
            supplied = getattr(request.constraints, name, None)
            value = getattr(artifact, name)
            _clear(output.missingFields, artifact, name, name, supplied or (
                value if value and _contains(source, value) else None
            ))
        violations.extend(_owner_lengths(artifact))
        return list(dict.fromkeys(violations))

    if not isinstance(artifact, ScheduleArtifact | TimelineArtifact | ChecklistArtifact):
        return violations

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
    if isinstance(artifact, ScheduleArtifact) and not violations:
        warning = _overlap_warning(artifact.items)
        if warning is not None:
            output.warnings.append(warning)
    return violations
