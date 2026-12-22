"""Compose text over a photograph. No generative redraw or cropping of the original."""
import re
from functools import lru_cache
from io import BytesIO
from pathlib import Path
from typing import Literal

from PIL import Image, ImageColor, ImageDraw, ImageFilter, ImageFont, ImageOps, ImageStat
from pydantic import Field

from app.copilot.schemas import ClosedModel
from app.providers.images.base import Image as BannerImage

SIZE = (1536, 864)
MAX_BYTES = 10 * 1024 * 1024


class Layout(ClosedModel):
    position: Literal["left", "right", "top", "bottom"]
    accent: str = Field(pattern=r"^#[0-9a-fA-F]{6}$")
    font: Literal["sans", "serif"]
    overlay: Literal["medium", "strong"]


class PhotoPlan(ClosedModel):
    layouts: list[Layout] = Field(min_length=4, max_length=4)
    subtitle: str = Field(max_length=90)
    audience: str = Field(max_length=64)
    highlights: list[str] = Field(max_length=4)


def encode(image, *, quality=94):
    buf = BytesIO()
    image.save(buf, "JPEG", quality=quality, subsampling=0)
    return buf.getvalue()


def normalize(data):
    if not 0 < len(data) <= MAX_BYTES:
        raise ValueError("size")
    with Image.open(BytesIO(data), formats=("JPEG", "PNG", "WEBP")) as src:
        if src.width * src.height > 24_000_000 or getattr(src, "is_animated", False):
            raise ValueError("unsupported image")
        src.thumbnail((3072, 3072), Image.Resampling.LANCZOS)
        oriented = ImageOps.exif_transpose(src).convert("RGBA")
        flat = Image.new("RGB", oriented.size, "white")
        flat.paste(oriented, mask=oriented.getchannel("A"))
        return encode(flat, quality=96)


def preview(data):
    with Image.open(BytesIO(data)) as src:
        src.thumbnail((896, 504))
        return encode(src.convert("RGB"), quality=84)


@lru_cache(maxsize=128)
def font(size, face="sans", bold=True):
    if face == "sans":
        weight = "ExtraBold" if bold else "Medium"
        path = Path(__file__).with_name("fonts") / f"BeVietnamPro-{weight}.ttf"
        return ImageFont.truetype(str(path), size)
    base = "DejaVuSerif"
    file = Path("/usr/share/fonts/truetype/dejavu") / (base + ("-Bold" if bold else "") + ".ttf")
    if not file.exists():
        base = "times"
        file = base + ("bd" if bold else "") + ".ttf"
    return ImageFont.truetype(str(file), size)


def wrap(text, face, width):
    lines, current = [], ""
    for word in text.split():
        if current and face.getlength(current + " " + word) > width:
            lines.append(current)
            current = ""
        while face.getlength(word) > width:
            end = max(1, int(len(word) * width / face.getlength(word)))
            while end > 1 and face.getlength(word[:end]) > width:
                end -= 1
            lines.append(word[:end])
            word = word[end:]
        current = (current + " " + word).strip()
    if current:
        lines.append(current)
    # Avoid isolated words on the last line, especially on centred posters.
    for index in range(len(lines) - 1, 0, -1):
        while " " in lines[index - 1]:
            head, _, tail = lines[index - 1].rpartition(" ")
            candidate = tail + " " + lines[index]
            if face.getlength(candidate) >= face.getlength(lines[index - 1]):
                break
            lines[index - 1], lines[index] = head, candidate
    return lines


def canvas(photo):
    fitted = ImageOps.contain(photo, SIZE, Image.Resampling.LANCZOS)
    if fitted.size == SIZE:
        return fitted
    base = ImageOps.fit(photo, SIZE).filter(ImageFilter.GaussianBlur(34))
    base.paste(fitted, ((SIZE[0]-fitted.width)//2, (SIZE[1]-fitted.height)//2))
    return base


def default_layouts(base):
    small = base.convert("L").resize((128, 72)).filter(ImageFilter.FIND_EDGES)
    regions = {"left": (2, 2, 60, 70), "right": (68, 2, 126, 70),
               "top": (2, 2, 126, 32), "bottom": (2, 40, 126, 70)}
    def quietest(a, b):
        return min((a, b), key=lambda k: ImageStat.Stat(small.crop(regions[k])).mean[0])
    return [Layout(position=quietest("left", "right"), accent="#78EDE0", font="sans",
                   overlay="strong"),
            Layout(position=quietest("bottom", "top"), accent="#FFCF82", font="serif",
                   overlay="medium")]


def _icon(draw, kind, x, y, color):
    if kind == "date":
        draw.rounded_rectangle((x, y-12, x+28, y+13), 5, outline=color, width=3)
        draw.line((x, y-4, x+28, y-4), fill=color, width=3)
        for offset in (7, 21):
            draw.line((x+offset, y-16, x+offset, y-9), fill=color, width=3)
    else:
        draw.ellipse((x+2, y-14, x+26, y+10), fill=color)
        draw.polygon([(x+4, y+4), (x+24, y+4), (x+14, y+17)], fill=color)
        draw.ellipse((x+9, y-7, x+19, y+3), fill="#101C30")


def _venue_lines(text, width, size):
    """Keep venue components together, shrinking slightly before wrapping a long name."""
    parts = [p.strip() for p in re.split(r"[,;\n]+|\s+[–—|-]\s+", text) if p.strip()]
    if len(parts) < 2:
        parts = [text]
    elif len(parts) > 3:
        parts = [*parts[:2], ", ".join(parts[2:])]
    for px in range(size, min(23, size)-1, -1):
        face = font(px, bold=False)
        if all(face.getlength(part) <= width for part in parts):
            break
    return face, [line for part in parts for line in wrap(part, face, width)]


def _venue_block(draw, venue, box, ink, size):
    if not venue:
        return
    face, lines = _venue_lines(venue, box[2]-4, size)
    text = "\n".join(lines)
    if len(lines)*int(face.size*1.24) > box[3]:
        # Reflow inside the fixed box if the complete address needs more space.
        text = re.sub(r"[,;]\s*|\s+[–—|-]\s+", "\n", venue, count=1)
    _block(draw, text, box, ink, face.size, bold=False)


def _block(draw, text, box, ink, size, *, face="sans", bold=True):
    """Fit the complete string into its reserved region; never truncate a name or venue."""
    if not text:
        return
    x, y, w, h = box
    for px in range(size, 10, -1):
        f = font(px, face, bold)
        lines = [line for part in text.splitlines() for line in wrap(part, f, w-4)]
        step = int(px*1.24)
        if step*len(lines) <= h:
            break
    else:
        raise ValueError("Text exceeds banner safe area")
    y += (h-step*len(lines))//2
    for line in lines:
        draw.text((x, y+step//2), line, font=f, anchor="lm", fill=ink)
        y += step


def _bright(layout):
    rgb = ImageColor.getrgb(layout.accent)
    return rgb if sum(c*w for c, w in zip(rgb, (.21, .72, .07), strict=True)) > 140 else (
        255, 177, 78)


def _stage(base, poster, layout, facts, revised):
    """One compact programme column over a feathered, translucent navy wash."""
    right = layout.position == "right"
    x = 710 if right else 75
    strength = 180 if layout.overlay == "strong" else 161
    mask = Image.new("L", (SIZE[0], 1))
    for i in range(1050):
        t = min(1, (1050-i)/345)
        mask.putpixel((i, 0), round(strength*t*t*(3-2*t)))
    if right:
        mask = ImageOps.mirror(mask)
    ink = "#04172F"
    image = Image.composite(Image.new("RGB", SIZE, ink), base, mask.resize(SIZE))
    accent = _bright(layout)
    label = facts[0].upper()
    layer = Image.new("RGBA", SIZE)
    draw = ImageDraw.Draw(layer)
    date, venue = poster.get("date"), poster.get("venue")
    info = (100 if date else 0) + (125 if venue else 0)
    height = (86 if label else 0) + 296 + (50+info if info else 0)
    y = (SIZE[1]-height)//2 - 18
    if label:
        face = font(30)
        width = round(face.getlength(label))+56
        draw.rounded_rectangle((x, y, x+width, y+56), 8, fill=accent)
        draw.text((x+28, y+28), label, font=face, anchor="lm", fill=ink)
        y += 86
    _block(draw, poster["headline"], (x, y-12, 750, 296), "white", 90 if revised else 99)
    y += 296
    if info:
        draw.line((x, y+23, x+721, y+23), fill=(255, 255, 255, 116), width=2)
        draw.line((x, y+23, x+104, y+23), fill=accent, width=6)
        y += 50
    if date:
        _icon(draw, "date", x+3, y+50, accent)
        _block(draw, date, (x+63, y, 675, 100), "white", 44)
        y += 100
    if venue:
        _icon(draw, "venue", x+3, y+61, accent)
        _venue_block(draw, venue, (x+63, y, 675, 125), "white", 37)
    alpha = layer.getchannel("A")
    shadow = alpha.filter(ImageFilter.GaussianBlur(4))
    image.paste(ink, (0, 3, SIZE[0], SIZE[1]+3), shadow.point(lambda a: a//2))
    image.paste(layer, mask=alpha)
    return BannerImage(encode(image), "image/jpeg", *SIZE)


def _conference(base, poster, layout, facts, revised):
    """A bright asymmetric conference masthead with a separate information column."""
    image = base.copy()
    y = 0 if layout.position == "top" else 519
    ink = "#081D36"
    accent = _dark_accent(layout)
    draw = ImageDraw.Draw(image, "RGBA")
    opacity = 255 if layout.overlay == "strong" else 245
    draw.rectangle((0, y, 1536, y+345), fill=(255, 253, 247, opacity))
    edge = 345 if y == 0 else y
    draw.rectangle((0, edge-5, 540, edge+5), fill=accent)
    draw.rectangle((540, edge-5, 1536, edge+5), fill=ink)
    for i in range(5):
        draw.arc((-163+i*14, y-2+i*14, 163-i*14, y+324-i*14), -65, 65,
                 fill=(*accent, 115+i*28), width=5)
    label = facts[0].upper()
    x = 208
    has_info = poster.get("date") or poster.get("venue")
    width = 710 if has_info else 1240
    if label:
        _block(draw, " ".join(label), (x, y+36, width, 43), accent, 26)
    top = 82 if label else 25
    _block(draw, poster["headline"], (x, y+top, width, 315-top), ink, 74 if revised else 82)
    if has_info:
        draw.line((959, y+53, 959, y+292), fill=(*accent, 130), width=3)
        if poster.get("date"):
            date = poster["date"].replace(" · ", "\n", 1)
            _block(draw, date, (1005, y+45, 480, 98), accent, 38)
        _venue_block(draw, poster.get("venue"), (1005, y+148, 480, 158), ink, 31)
    return BannerImage(encode(image), "image/jpeg", *SIZE)


def _campaign(base, poster, layout, facts, revised):
    """Offset headline ribbons on the original photo, with a solid event-details strip."""
    image = base.copy()
    draw = ImageDraw.Draw(image, "RGBA")
    ink = "#071931"
    accent = _bright(layout)
    top = layout.position == "top"
    y = 52 if top else 480
    label = facts[0].upper()
    if label:
        w = int(font(28).getlength(label))+84
        draw.polygon([(74, y), (74+w, y), (w+57, y+60), (57, y+60)], fill=ink)
        _block(draw, label, (101, y+3, w-58, 52), "white", 28)
        y += 61
    title = poster["headline"].upper()
    for px in range(88 if revised else 100, 10, -1):
        f = font(px)
        lines = wrap(title, f, 1150)
        step = int(px*1.31)+12
        if len(lines)*step <= 288:
            break
    for n, line in enumerate(lines):
        x = 58 if n % 2 == 0 else 142
        w = round(f.getlength(line))+111
        bg, fg = (accent, ink) if n % 2 == 0 else (ink, "white")
        draw.polygon([(x+28, y), (x+w, y), (x+w-28, y+step), (x, y+step)], fill=bg)
        bounds = f.getbbox(line)
        baseline = y+(step-bounds[3]-bounds[1])//2
        draw.text((x+54, baseline), line, font=f, fill=fg)
        y += step
    date, venue = poster.get("date"), poster.get("venue")
    if date or venue:
        y = 726 if top else 0
        draw.rectangle((0, y, 1536, y+138), fill=ink)
        if date:
            _block(draw, date, (64, y+10, 598 if venue else 1408, 118), accent, 39)
        if venue:
            x = 745 if date else 64
            if date:
                draw.line((689, y+105, 711, y+33), fill=accent, width=6)
            _venue_block(draw, venue, (x, y+10, 1472-x, 118), "white", 32)
    return BannerImage(encode(image), "image/jpeg", *SIZE)


def _dark_accent(layout):
    rgb = ImageColor.getrgb(layout.accent)
    brightness = sum(c*w for c, w in zip(rgb, (.21, .72, .07), strict=True))
    return tuple(round(c*min(1, 115/max(1, brightness))) for c in rgb)


STYLES = ("light", "dynamic", "conference", "campaign")


_EVENT_TYPE = re.compile(
    r"\b(?:workshop|hội thảo|hội nghị|triển lãm|concert|talk\s?show|seminar|webinar|"
    r"lễ hội|tọa đàm|đêm nhạc|khóa học|giải đấu|festival|hackathon|meetup|conference)\b", re.I,
)


def _facts(brief, copy, headline=""):
    # Only event prose is eligible for optional copy. A prefix of the title or a form key
    # ("Hạng mục: ...") can still be an exact substring of the brief.
    source = re.split(r"(?im)^(?:Yêu cầu hình ảnh|Image requirements):", brief)[0]
    event_type = re.search(r"(?im)^Loại sự kiện:\s*([^\n]+)", source)
    label = _EVENT_TYPE.search(event_type[1] if event_type else source)
    prose = re.split(r"(?im)^(?:Mô tả|Description):", source, maxsplit=1)[-1]
    prose = re.sub(r"(?im)^(?:Tên sự kiện|Hạng mục|Địa điểm|Thời gian|Quy mô dự kiến|"
                   r"Hình thức|Thành phố|Loại sự kiện|Event title|Category|Venue):.*$", "", prose)
    prose = " ".join(prose.split())

    def words(value):
        return " " + " ".join(re.findall(r"\w+", value.casefold())) + " "

    title = words(headline)
    if label and words(label.group()) in title:
        label = None

    def extract(text):
        value = " ".join(text.split())
        if not value or ":" in value or re.match(r"(?i)^(?:hạng mục|category)\b", value):
            return ""
        if headline and (words(value) in title or title in words(value)):
            return ""
        match = re.search(r"(?<!\w)" + re.escape(value) + r"(?!\w)", prose, re.I)
        return match.group() if match else ""

    highlights = [extract(s) for s in copy.highlights if len(s) <= 24] if copy else []
    return (label.group() if label else "", extract(copy.subtitle) if copy else "",
            extract(copy.audience) if copy else "", list(dict.fromkeys(filter(None, highlights))))


def _pictogram(draw, x, y, index, ink, accent):
    if index == 0:
        draw.rounded_rectangle((x-22, y-17, x+22, y+13), 4, outline=ink, width=3)
        draw.line((x-27, y+19, x+27, y+19), fill=ink, width=3)
        draw.line((x-14, y+5, x-5, y-4, x+3, y+1, x+14, y-10), fill=accent, width=4)
    elif index == 1:
        draw.ellipse((x-20, y-20, x+10, y+10), outline=ink, width=3)
        draw.line((x+6, y+6, x+21, y+21), fill=accent, width=5)
        draw.line((x-12, y-5, x-7, y, x+2, y-11), fill=ink, width=3)
    elif index == 2:
        draw.rounded_rectangle((x-17, y-21, x+17, y+21), 5, outline=ink, width=3)
        for k in (-9, 0, 9):
            draw.line((x-9, y+k, x+9, y+k), fill=accent if not k else ink, width=3)
    else:
        for offset in (-16, 16, 0):
            cx, cy = x+offset, y-(5 if not offset else 0)
            color = accent if not offset else ink
            draw.ellipse((cx-6, cy-12, cx+6, cy), outline=color, width=3)
            draw.arc((cx-11, cy+5, cx+11, cy+26), 180, 360, fill=color, width=3)


def _poster(base, poster, layout, facts, revised, *, contrast=False):
    bg, ink = ("#FFFFFF", "#031329") if contrast else ("#F8FAFD", "#0A2444")
    accent = _dark_accent(layout)
    right = layout.position == "right"
    x = 780 if right else 68
    # Fade only the text side. Photo geometry and orientation stay intact.
    fade = Image.new("L", (SIZE[0], 1))
    solid = 750 if contrast or revised else (630 if layout.overlay == "strong" else 570)
    fade.putdata([round(255*min(1, max(0, (1010-i)/(1010-solid)))) for i in range(SIZE[0])])
    if right:
        fade = ImageOps.mirror(fade)
    image = Image.composite(Image.new("RGB", SIZE, bg), base, fade.resize(SIZE))
    draw = ImageDraw.Draw(image, "RGBA")
    label, subtitle, audience, points = facts
    # Fit required fields first. Decorative copy is expendable on very long titles.
    details = []
    for key in ("date", "venue"):
        if not poster.get(key):
            continue
        if key == "venue":
            f, lines = _venue_lines(poster[key], 558, 26 if revised else 25)
        else:
            f = font(26 if revised else 25)
            lines = wrap(poster[key], f, 558)
        details.append((key, f, lines, 34*len(lines)+32))
    small = font(27, bold=False)
    sub = wrap(subtitle, small, 680) if subtitle else []
    if len(sub) > 2:
        sub = []
    if small.getlength(audience) > 648:
        audience = ""
    for compact in (False, True):
        if compact:
            sub, audience, points = [], "", []
        fixed = ((58 if label else 0) + (len(sub)*34+16 if sub else 0)
                 + (48 if audience else 0) + (150 if points else 0)
                 + sum(d[3]+12 for d in details) + 36)
        for size in range(86 if revised else 96, 15 if compact else 39, -2):
            title_font = font(size)
            title = wrap(poster["headline"], title_font, 686)
            step = int(size*1.15)
            total = fixed + step*len(title)
            if total <= 776:
                break
        if total <= 776:
            break
    if total > 776:
        return _stage(base, poster, layout, facts, revised)
    y = (864-total)//2
    if label:
        tracking = "  ".join(label.upper())
        lf = font(21, bold=False)
        if lf.getlength(tracking) > 530:
            tracking = label.upper()
        draw.line((x, y+14, x+40, y+14), fill=accent, width=3)
        draw.text((x+58, y+14), tracking, font=lf, anchor="lm", fill=ink)
        y += 58
    for i, line in enumerate(title):
        color = accent if i == len(title)-1 and len(title) > 1 else ink
        draw.text((x, y+step//2), line, font=title_font, anchor="lm", fill=color)
        y += step
    y += 16
    for line in sub:
        draw.text((x, y+17), line, font=small, anchor="lm", fill=ink)
        y += 34
    if sub:
        y += 16
    if audience:
        draw.rectangle((x, y+2, x+5, y+29), fill=accent)
        draw.text((x+20, y+16), audience, font=small, anchor="lm", fill=ink)
        y += 48
    y += 20
    line_color = (13, 41, 76, 105)
    for key, f, lines, h in details:
        draw.rounded_rectangle((x, y, x+676, y+h), radius=15,
                               fill=(255, 255, 255, 190),
                               outline=line_color, width=2)
        _icon(draw, key, x+28, y+h//2, ink)
        draw.line((x+82, y+12, x+82, y+h-12), fill=line_color, width=2)
        for j, line in enumerate(lines):
            draw.text((x+102, y+33+j*34), line, font=f, anchor="lm", fill=ink)
        y += h+12
    if points:
        width = 676 // len(points)
        for i, point in enumerate(points):
            cx = x + width*i + width//2
            if i:
                draw.line((cx-width//2, y+40, cx-width//2, y+108), fill=line_color, width=2)
            _pictogram(draw, cx, y+46, i, ink, accent)
            f = font(21, bold=False)
            for k, line in enumerate(wrap(point, f, width-10)):
                draw.text((cx, y+91+k*25), line, font=f, fill=ink, anchor="mm")
    return BannerImage(encode(image), "image/jpeg", *SIZE)


def compose(data, poster, layouts=None, *, alternate=False, previous=(), slots=(0, 1, 2, 3),
            designs=None, brief="", copy=None, adjustments=None, positions=None):
    with Image.open(BytesIO(data)) as src:
        base = canvas(src.convert("RGB"))
    defaults = default_layouts(base)
    facts = _facts(brief, copy, poster["headline"] if poster else "")
    result = []
    for slot in slots:
        style = STYLES[slot]
        band = slot >= 2
        allowed = ("top", "bottom") if band else ("left", "right")
        layout = layouts[slot] if layouts else defaults[int(band)]
        if layout.position not in allowed:
            layout = layout.model_copy(update={"position": defaults[int(band)].position})
        revised = alternate or slot < len(previous)
        action = (adjustments or {}).get(str(slot+1))
        if revised and not layouts and not action:
            layout = layout.model_copy(update={
                "position": allowed[1-allowed.index(layout.position)], "overlay": "strong"})
        if action in allowed:
            layout = layout.model_copy(update={"position": action})
        if action == "contrast":
            accent = "#9C4300" if slot in (0, 2) else "#FFD68A"
            layout = layout.model_copy(update={"overlay": "strong", "accent": accent})
        if positions is not None:
            positions[slot+1] = layout.position
        if designs is not None:
            designs.append(style)
        if not poster:
            # No typography or synthetic scenery. Four subtle, directional tonal variants.
            tint = ("#FFEDD5", "#0D2342", "#164E63", "#312E81")[slot]
            gradient = Image.linear_gradient("L").rotate(slot*90).resize(SIZE)
            mask = gradient.point(lambda v, divisor=4 if revised else 6: v // divisor)
            image = Image.composite(Image.new("RGB", SIZE, tint), base, mask)
            result.append(BannerImage(encode(image), "image/jpeg", *SIZE))
        else:
            renderer = (_poster, _stage, _conference, _campaign)[slot]
            copy_fields = (facts[0], "", "", []) if action == "simplify" else facts
            spaced = action == "spacing" if action else revised
            options = {"contrast": action == "contrast"} if slot == 0 else {}
            result.append(renderer(base, poster, layout, copy_fields, spaced, **options))
    return result
