"""Construct a banner background prompt from server-side generation context."""

import re

# Leave room under the FLUX model's 2,048-character prompt limit for the crop instruction.
_MAX_SCENE_LENGTH = 1800
_RULES = (
    "Create a purely visual event banner. Absolutely no text, letters, numbers, logos, signage, "
    "symbols resembling writing, or pseudo-text. Anonymous people only when genuinely needed."
)
# English category scenes remain available when the optional scene writer is unavailable.
_SCENES = {
    "TECH": "abstract blue and violet geometric forms with precise luminous digital grids",
    "MUSIC": "sculptural musical instruments with dramatic colored beams and soft stage haze",
    "FOOD": "carefully arranged dishes, fresh ingredients and warm decorative lighting",
    "ART": "a contemporary gallery with large colorful abstract artworks and soft gallery lighting",
    "BUSINESS": "an elegant architectural composition with warm materials and subtle gold accents",
    "SPORTS": "dynamic athletic forms and graphic motion lines in a dramatic stadium palette",
    "EDUCATION": "a creative workspace with learning materials, clean surfaces and warm natural light",
    "ENTERTAINMENT": "a theatrical arrangement of colored lights, sculptural forms and subtle confetti",
}
# OpenAI renders Vietnamese lettering correctly; Cloudflare still gets the text-free rule.
_LETTERING = (
    "Render exactly this Vietnamese text as clean, perfectly spelled sans-serif lettering with "
    "correct diacritics, large and clearly legible in calm negative space: title \"{headline}\"{sub}. "
    "No other text, letters, numbers, logos, signage or watermarks. "
    "Anonymous people only when genuinely needed."
)
_DEFAULT_SCENE = "an elegant abstract event space with layered forms, rich color and soft directional light"
_ONLINE = "staged as an online livestream: a modern broadcast studio set with cameras and soft lights"
_STYLE = "Wide cinematic key visual with a polished composition."
_CATEGORY_LABELS = {
    "công nghệ": "TECH", "âm nhạc": "MUSIC", "ẩm thực": "FOOD", "nghệ thuật": "ART",
    "doanh nghiệp": "BUSINESS", "thể thao": "SPORTS", "giáo dục": "EDUCATION",
    "giải trí": "ENTERTAINMENT",
}
_CATEGORY_LINE = re.compile(r"^\s*(?:hạng mục|category)\s*:\s*(.+?)\s*$", re.IGNORECASE | re.MULTILINE)


_IMAGE_REQUIREMENTS = re.compile(
    r"^\s*(?:yêu\s+cầu\s+hình\s+ảnh|image\s+requirements?)\s*:\s*(.+?)\s*$",
    re.IGNORECASE | re.MULTILINE,
)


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
    scene: str | None = None, headline: str | None = None, subline: str | None = None,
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
         ("Organizer image requirements", request.group(1) if request else None))
        if value and value.strip()
    ]
    rules = _RULES
    if headline and headline.strip():
        sub = f', and below it a smaller line "{subline.strip()}"' if subline and subline.strip() else ""
        rules = _LETTERING.format(headline=headline.strip(), sub=sub)
    # Reserve space for the full final rule line inside the overall prompt cap.
    text = "\n".join([scene, _STYLE, *art_direction])[:_MAX_SCENE_LENGTH - len(rules) - 1]
    return f"{text}\n{rules}"
