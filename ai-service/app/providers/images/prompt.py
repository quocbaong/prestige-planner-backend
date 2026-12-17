"""Construct a banner background prompt from server-side generation context."""

import re

# Leave room under the FLUX model's 2,048-character prompt limit for the crop instruction.
_MAX_SCENE_LENGTH = 1800
_RULES = (
    "Create a purely visual event banner. Absolutely no text, letters, numbers, logos, signage, "
    "symbols resembling writing, or pseudo-text; book pages and screens stay blank. "
    "No people, no hands, no faces."
)
# English category scenes remain available when the optional scene writer is unavailable.
_SCENES = {
    "TECH": "a tidy modern workspace with laptops, a tablet and soft daylight on clean desks",
    "MUSIC": "musical instruments resting on an empty stage under warm natural spotlights",
    "FOOD": "carefully arranged dishes and fresh ingredients on a wooden table in daylight",
    "ART": "a contemporary gallery with large colorful abstract artworks and soft gallery lighting",
    "BUSINESS": "an elegant empty conference room with warm materials and city views",
    "SPORTS": "an empty sports venue in morning light with equipment ready for the event",
    "EDUCATION": "a calm classroom with learning materials, clean surfaces and warm natural light",
    "ENTERTAINMENT": "an empty stage set with tasteful lights and decorations before the show",
}
_DEFAULT_SCENE = "an elegant empty event space prepared for guests, in soft natural light"
_ONLINE = (
    "staged as an online livestream: a modern broadcast studio set "
    "with cameras and soft lights"
)
_STYLE = (
    "Natural, realistic look: true-to-life colours, soft natural light, gentle shadows; no neon "
    "glow, no sci-fi effects, no oversaturation. A complete, balanced composition "
    "filling the frame."
)
# OpenAI renders Vietnamese lettering correctly; Cloudflare only ever gets text-free prompts.
_POSTER = (
    "Professional 16:9 event poster banner, polished graphic design. Illustration on the right: "
    "{scene}. Clean typographic layout on the left with perfectly spelled Vietnamese text and "
    "correct diacritics:\n{lines}\nOnly the text above, and only in the layout: the illustration "
    "itself has no lettering, so book covers, spines, screens and signs stay blank. No logos, QR "
    "codes, signatures or watermarks. No people, no hands, no faces."
)
_CATEGORY_LABELS = {
    "công nghệ": "TECH", "âm nhạc": "MUSIC", "ẩm thực": "FOOD", "nghệ thuật": "ART",
    "doanh nghiệp": "BUSINESS", "thể thao": "SPORTS", "giáo dục": "EDUCATION",
    "giải trí": "ENTERTAINMENT",
}
_CATEGORY_LINE = re.compile(
    r"^\s*(?:hạng mục|category)\s*:\s*(.+?)\s*$", re.IGNORECASE | re.MULTILINE,
)


_IMAGE_REQUIREMENTS = re.compile(
    r"^[ \t]*(?:yêu cầu hình ảnh|image requirements?)[ \t]*:[ \t]*(.*)\Z",
    re.IGNORECASE | re.MULTILINE | re.DOTALL,
)


def wants_no_text(brief: str) -> bool:
    # A structured UI brief also contains the event description, which is not art direction.
    request = _IMAGE_REQUIREMENTS.search(brief)
    if request:
        guidance = request[1]
    elif re.match(r"(?i)^\s*(?:tên sự kiện|event title|event name)\s*:", brief):
        return False
    else:
        guidance = brief
    return bool(re.search(
        r"\b(?:không\s+(?:(?:có|chèn|thêm|dùng|viết|hiển thị)\s+)?(?:chữ|văn bản|text)"
        r"|no (?:text|lettering|words)|without (?:any )?text|text[- ]free)\b", guidance, re.I,
    ))


def event_category(brief: str) -> str | None:
    match = _CATEGORY_LINE.search(brief or "")
    if not match:
        return None
    value = match.group(1).strip()
    code = _CATEGORY_LABELS.get(value.lower(), value.upper())
    return code if code in _SCENES else None


def build_image_prompt(
    brief: str, *, theme: str | None = None, mood: str | None = None,
    colours: str | None = None, event_format: str | None = None, locale: str = "vi-VN",
    scene: str | None = None, poster: dict | None = None,
) -> str:
    custom_scene = scene.strip()[:600] if scene else None
    scene = f"Scene: {custom_scene or _SCENES.get(event_category(brief), _DEFAULT_SCENE)}"
    request = _IMAGE_REQUIREMENTS.search(brief or "")
    if (event_format or "").upper() == "ONLINE":
        scene += f", {_ONLINE}"
    art_direction = [
        f"{label}: {value.strip()}" for label, value in
        (("Theme", theme), ("Mood", mood), ("Colours", colours),
         # Only an English brief helps the model; a Vietnamese one makes it draw unrelated scenes.
         ("Brief", brief if locale.startswith("en") and not custom_scene else None),
         ("Organizer image requirements (visual guidance only, never written as text)",
          request.group(1) if request else None))
        if value and value.strip()
    ]
    if poster and poster.get("headline") and not wants_no_text(brief or ""):
        return "\n".join([
            _POSTER.format(scene=scene.removeprefix("Scene: "), lines=poster_lines(poster)),
            *art_direction,
        ])
    # Reserve space for the full final rule line inside the overall prompt cap.
    text = "\n".join([scene, _STYLE, *art_direction])[:_MAX_SCENE_LENGTH - len(_RULES) - 1]
    return f"{text}\n{_RULES}"


def poster_lines(poster: dict) -> str:
    """Lay out the poster text in the order of the reference design; empty fields are skipped."""
    def quoted(*keys):
        return " / ".join(f'"{poster[key]}"' for key in keys if poster.get(key))

    lines = [
        ("- small spaced label with thin lines on both sides: ", quoted("label")),
        ("- very large bold headline: ", quoted("headline")),
        ("- subtitle: ", quoted("subtitle")),
        ("- one short line: ", quoted("audience")),
        ("- info block with a calendar icon: ", quoted("date", "time")),
        ("- info block with a location pin icon: ", quoted("venue", "address")),
    ]
    highlights = [item for item in poster.get("highlights") or [] if item]
    if highlights:
        captions = ", ".join(f'"{item}"' for item in highlights)
        lines.append((f"- a row of {len(highlights)} small line icons with captions: ", captions))
    return "\n".join(prefix + value for prefix, value in lines if value)
