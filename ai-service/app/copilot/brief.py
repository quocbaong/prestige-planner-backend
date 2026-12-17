"""Extract organizer-supplied facts without a model call or a quota charge."""

import re
import unicodedata
from decimal import Decimal

from app.copilot.schemas import TicketDraft

_CITY = re.compile(
    r"(?<!\w)(?:(?:tp\.?|thành phố)\s*)?"
    r"(?:hồ chí minh|hcm|hà nội|đà nẵng|hải phòng|cần thơ|huế|đà lạt|nha trang|"
    r"quy nhơn|vũng tàu|biên hòa|thủ đức|hội an|bắc ninh|bình dương|đồng nai|"
    r"quảng ninh|khánh hòa|nghệ an|lâm đồng|thanh hóa|đắk lắk|hải dương)(?!\w)",
    re.I,
)
_PLACE = re.compile(
    r"\b(?:địa điểm(?: tổ chức)?|địa chỉ(?: cụ thể)?|venue|address)\s*(?:[:\-]|(?i:là)\b)\s*"
    r"|\b(?:tại|ở)\s+(?=(?:số\s+)?\d|[A-ZÀ-ỸĐ]|(?i:hội trường|trung tâm|nhà hát|"
    r"khách sạn|sân vận động|trường|đại học|nhà văn hóa|công viên|phòng|quán|rạp))"
)
_STREET = re.compile(r"^(?:số\s+)?\d+[a-z]?(?:[/\-]\d+\w*)*\s+\D|^(?:đường|phố)\s+", re.I)


def official_title(brief: str, form_facts: str | None) -> str | None:
    """Only override generated copy for explicitly named events, never a topic alone."""
    # buildFormFacts puts the confirmed title first. Other lines may be free-form prose.
    confirmed = re.match(r"(?i)^(?:tên sự kiện|event title|event name):[ \t]*([^\r\n]+)",
                         (form_facts or "").strip())
    if confirmed and confirmed[1].strip():
        return confirmed[1].strip()
    label = re.search(
        r"(?i)\b(?:tên (?:sự kiện|workshop|hội thảo|chính thức)|event (?:title|name))"
        r"[ \t]*(?:là\b|is\b|:)[ \t]*|"
        r"\b(?:sự kiện|workshop|hội thảo|hội nghị|webinar|event|đêm nhạc|chương trình)"
        r"\s+(?:mang tên|có tên là|tên là|titled|named)\s+",
        brief,
    )
    rest = brief[label.end():] if label else brief
    quoted = re.match(r"""["“«]([^"”»\n]+)["”»]""", rest) if label else re.search(
        r"""(?i)\b(?:workshop|hội thảo|sự kiện|event|webinar)\s+["“«]([^"”»\n]+)["”»]""",
        rest,
    )
    if quoted:
        return quoted[1].strip() or None
    if label:
        name = re.split(
            r"[\r\n;]|[.!?]\s+|,\s+(?=(?:địa điểm|thời gian|quy mô|sức chứa|giá vé|"
            r"đăng ký|dự kiến|gồm|có|với|tổ chức|số lượng|mô tả)\b|\d)"
            r"|,?\s+(?=(?:diễn ra|được tổ chức|tổ chức tại|vào ngày|"
            r"tại (?:hội trường|nhà hát|phòng|trung tâm|sân|trường|khách sạn)|"
            r"cho \d+ (?:người|sinh viên))\b|(?:ngày|lúc|từ|on|at) \d)",
            rest, maxsplit=1, flags=re.I,
        )[0].strip().rstrip(".")
        return name.strip("'") or None
    return None


def location(brief: str) -> dict[str, str]:
    result = {}
    text = unicodedata.normalize("NFC", brief)
    # Keep the original text. Never infer a city from the name of a venue.
    text = re.sub(
        r"(?i)\b(địa điểm(?: tổ chức)?|địa chỉ(?: cụ thể)?|venue|address|tại|ở)\b",
        lambda m: m[0].lower(),
        text,
    )
    city = re.search(r"(?i)\b(?:thành phố|tỉnh|city)\s*:\s*([^,;\n!?]{1,100})", text)
    if city:
        result["city"] = city[1].strip(" .")
    for match in _PLACE.finditer(text):
        raw = re.split(
            r"[;\n!?]|(?<!TP)(?<!Q)(?<!P)\.\s+|(?:,\s*|\s+)(?:vào|lúc|từ(?=\s+\d)|ngày|"
            r"diễn ra|bắt đầu|kết thúc|với|quy mô|dự kiến|sức chứa|hạng vé|giá vé|"
            r"địa chỉ|thời gian|có|cho|đăng ký|gồm|số lượng|thành phố(?=:)|\d+\s+người)\b",
            text[match.end() : match.end() + 500],
            maxsplit=1,
            flags=re.I,
        )[0].strip(" ,.-")
        if not raw or re.match(
            r"(?i)(?:zoom|online|google meet|teams|https?://|trực tuyến)\b",
            raw,
        ):
            continue
        raw = re.sub(r"\s+[-–—]\s+(?=(?:số\s+)?\d)", ", ", raw, flags=re.I)
        parts = [part.strip() for part in raw.split(",") if part.strip()]
        if not parts:
            continue
        if _CITY.fullmatch(parts[-1]):
            result["city"] = parts.pop()
        if not parts:
            continue
        address_label = match[0].startswith(("địa chỉ", "address"))
        if not address_label:
            split = next((i for i, part in enumerate(parts) if _STREET.match(part)), len(parts))
            venue = ", ".join(parts[:split])
            if venue and len(venue) <= 300:
                result.setdefault("venue", venue)
            parts = parts[split:]
        if parts and (address_label or _STREET.match(parts[0])):
            result.setdefault("address", ", ".join(parts))
    return result


def canonical_place(value: str) -> str:
    value = unicodedata.normalize("NFC", value).casefold()
    value = re.sub(r"\b(?:thành phố|tp\.?)\s*", "tp ", value)
    value = re.sub(r"\b(?:tp )?(?:hcm|hồ chí minh)\b", "hồ chí minh", value)
    value = re.sub(r"\b([qp])\.?\s*(?=\d)", lambda m: "quận " if m[1] == "q" else "phường ", value)
    return " ".join(re.sub(r"[,.;]", " ", value).split())


_TIER = re.compile(
    r"(?<!\w)(?:(?P<qty>\d+(?:[.,]\d{3})*)\s+)?(?:hạng\s+)?(?:vé\s+)?"
    r"(?P<name>vvip|vip|ga|sv|thường|phổ thông|tiêu chuẩn|standard|regular|early[ -]bird|"
    r"sinh viên|học sinh|miễn phí|free|premium|gold|silver|platinum|general admission|"
    r"(?<=vé )[^\W\d_][\w -]{0,38}?(?=\s+(?:giá\s*:?\s*|:\s*)\d))"
    r"(?!\w)",
    re.I,
)
_MONEY = re.compile(
    r"(?<![\d.,])(?P<n>\d+(?:[.,]\d{3})*(?:[.,]\d{1,2}(?=\s*triệu))?)"
    r"\s*(?P<unit>nghìn|ngàn|k|triệu|vnđ|vnd|đồng|đ)(?!\w)",
    re.I,
)


def ticket_drafts(brief: str) -> list[TicketDraft]:
    if not re.search(r"\b(?:vé|tickets?)\b|(?:^|\n)\s*early[ -]bird\s+\d", brief, re.I):
        return []
    tiers = []
    limit = re.search(
        r"(?i)(?:mỗi đơn(?: hàng)?\s*(?:được mua |mua )?(?:tối đa )?"
        r"|tối đa\s+)(\d{1,6})\s*vé\s*(?:/|mỗi )\s*đơn\b",
        brief,
    )
    if not limit:
        limit = re.search(
            r"(?i)mỗi đơn(?: hàng)?\s*(?:được mua |mua )?(?:tối đa )?"
            r"(\d{1,6})\s*vé\b",
            brief,
        )
    brief = re.sub(r"(?i)\b\d+\s+(?:hạng|loại)\s+vé\b", "vé", brief)
    for line in re.split(r"[;\n!?]|\.\s+", brief):
        matches = list(_TIER.finditer(line))
        for i, m in enumerate(matches):
            before = line[: m.start()]
            if not (
                re.search(r"\bvé\b", m[0], re.I)
                or re.search(r"(?i)(?:vé|tickets?)\s*[:\-]?\s*$", before)
                or (
                    i
                    and re.search(r"(?i)\bvé\b", before)
                    and re.search(r"(?i)(?:,|và|/)\s*$", before)
                )
                or (
                    not before.strip()
                    and re.match(r"(?i)^\s*(?:VIP|VVIP|Early Bird|Standard|GA|SV)\b", line)
                )
            ):
                continue
            tail = line[m.end() : matches[i + 1].start() if i + 1 < len(matches) else len(line)]
            tail = re.split(r"(?i)\b(?:mỗi|tối đa|giới hạn|ưu đãi|giảm giá|phụ thu)\b", tail)[0]
            qty = re.search(r"(?i)(?:số lượng|sl)\s*:?\s*(\d+)|(\d+)\s+vé\b", tail)
            count = m["qty"] or (next(x for x in qty.groups() if x) if qty else None)
            if m["qty"] and not re.search(r"\bvé\b", m[0], re.I):
                count = None
            quantity = int(re.sub(r"[.,]", "", count)) if count and len(count) < 12 else None
            money = list(_MONEY.finditer(tail))
            tail = tail.rstrip(" ,.")
            bare = re.search(
                r"(?i)(?:giá\s*:?|:)\s*(\d{4,12}|\d{1,3}(?:[.,]\d{3})+)(?![\d.,]|\s*vé)", tail
            )
            price = None
            if m["name"].casefold() in {"miễn phí", "free"} or re.search(r"(?i)\bmiễn phí\b", tail):
                price = 0
            elif len(money) == 1 and len(money[0]["n"]) < 17:
                unit = money[0]["unit"].casefold()
                factor = {"nghìn": 1000, "ngàn": 1000, "k": 1000, "triệu": 1000000}.get(unit, 1)
                number = money[0]["n"]
                if unit == "triệu" and re.fullmatch(r"\d+[.,]\d{1,2}", number):
                    price = int(Decimal(number.replace(",", ".")) * factor)
                else:
                    price = int(re.sub(r"[.,]", "", number)) * factor
                if price > 9007199254740991:
                    price = None
            elif not money and bare:
                price = int(re.sub(r"[.,]", "", bare[1]))
            tiers.append(
                TicketDraft(
                    name=m["name"],
                    price=price,
                    totalQuantity=quantity or None,
                    maxPerOrder=(int(limit[1]) or None) if limit else None,
                )
            )
            if len(tiers) == 30:
                return tiers
    return tiers
