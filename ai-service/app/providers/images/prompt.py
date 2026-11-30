"""Construct a banner background prompt from server-side generation context."""

# Leave room under the FLUX model's 2,048-character prompt limit for the crop instruction.
_MAX_SCENE_LENGTH = 1800
_RULES = (
    "Create an event banner background with a purely visual scene, no text, no letters, "
    "no numbers, no logos, no signage. "
    "No text, no letters, no logos, no brand marks, no real or famous people."
)


def build_image_prompt(
    brief: str, *, theme: str | None = None, mood: str | None = None,
    colours: str | None = None,
) -> str:
    art_direction = [
        f"{label}: {value.strip()}" for label, value in
        (("Theme", theme), ("Mood", mood), ("Colours", colours), ("Brief", brief))
        if value and value.strip()
    ]
    scene = "\n".join(art_direction)[:_MAX_SCENE_LENGTH]
    return f"{scene}\n{_RULES}" if scene else _RULES
