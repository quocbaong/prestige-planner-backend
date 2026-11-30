"""Construct a banner background prompt from server-side generation context."""

import re

# Leave room under the FLUX model's 2,048-character prompt limit for the crop instruction.
_MAX_SCENE_LENGTH = 1800
_RULES = (
    "Create an event banner background with a purely visual scene, no text, no letters, "
    "no numbers, no logos, no signage. "
    "No text, no letters, no logos, no brand marks, no real or famous people."
)
# English category scenes remain available when the optional scene writer is unavailable.
_SCENES = {
    "TECH": "a modern technology conference hall, a wide stage glowing with abstract blue and "
            "violet light patterns and futuristic geometric shapes, attendees seen from behind",
    "MUSIC": "a live music concert stage with dramatic spotlights, light haze and a cheering "
             "crowd seen from behind",
    "FOOD": "a lively food festival with colourful stalls, steaming dishes and warm string lights",
    "ART": "a contemporary art exhibition gallery with large colourful abstract artworks and "
           "soft gallery lighting",
    "BUSINESS": "a professional business conference with a bright stage, elegant seating and "
                "people networking, seen from behind",
    "SPORTS": "a dynamic sports event in a stadium with athletes in motion and dramatic lighting",
    "EDUCATION": "an inspiring workshop in a lecture hall, students listening to a speaker on "
                 "stage, seen from behind, warm natural light",
    "ENTERTAINMENT": "a festive entertainment show stage with colourful lights, confetti and an "
                     "excited audience",
}
_DEFAULT_SCENE = ("a vibrant event venue with a lit stage, elegant decorations and attendees "
                  "seen from behind")
_ONLINE = "staged as an online livestream: a modern broadcast studio set with cameras and soft lights"
_STYLE = ("Wide cinematic event key visual, photorealistic, high detail, professional event "
          "photography.")
_CATEGORY_LABELS = {
    "công nghệ": "TECH", "âm nhạc": "MUSIC", "ẩm thực": "FOOD", "nghệ thuật": "ART",
    "doanh nghiệp": "BUSINESS", "thể thao": "SPORTS", "giáo dục": "EDUCATION",
    "giải trí": "ENTERTAINMENT",
}
_CATEGORY_LINE = re.compile(r"^\s*(?:hạng mục|category)\s*:\s*(.+?)\s*$", re.IGNORECASE | re.MULTILINE)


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
    scene: str | None = None,
) -> str:
    custom_scene = scene.strip()[:600] if scene else None
    scene = f"Scene: {custom_scene or _SCENES.get(event_category(brief), _DEFAULT_SCENE)}"
    if (event_format or "").upper() == "ONLINE":
        scene += f", {_ONLINE}"
    art_direction = [
        f"{label}: {value.strip()}" for label, value in
        (("Theme", theme), ("Mood", mood), ("Colours", colours),
         # Only an English brief helps the model; a Vietnamese one makes it draw unrelated scenes.
         ("Brief", brief if locale.startswith("en") and not custom_scene else None))
        if value and value.strip()
    ]
    # Reserve space for the full final rule line inside the overall prompt cap.
    text = "\n".join([scene, _STYLE, *art_direction])[:_MAX_SCENE_LENGTH - len(_RULES) - 1]
    return f"{text}\n{_RULES}"
