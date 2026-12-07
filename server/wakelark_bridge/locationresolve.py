"""
One place to decide where a lookup (weather, "nearest X", later lookups) happens.

The phone's setting "Location for the assistant" has four values (header x-location-mode):
send (a fix rides with turns that need one), ask (the phone asks first), none (no access),
fixed (a place picked on a map, always supplied). A place spoken in the request beats the
setting: "weather in 62701", "weather in Austin, Texas", "nearest gas station in Springfield",
"weather at home". Pure functions, no network: weather.py and the bridge's [place] note
both call these, so the rules live in one file and are table-tested.

The end of the file reads the phone's x-location header into the turn's "[location]" line,
and removes coordinates from anything the bridge writes to its logs.
"""
from __future__ import annotations

import re

MODES = ("send", "ask", "none", "fixed")
HOME = "home"

# Words that make a request depend on where the user is.
_NEEDS = re.compile(
    r"\b(?:weather|forecast|temperature|rain(?:ing)?|snow(?:ing)?|umbrella|humid(?:ity)?|"
    r"nearest|closest|nearby|near me|near here|around here|close by|close to me|around me|"
    r"how far|open now|where am i|my location|"
    r"gas stations?|pharmac(?:y|ies)|hardware stores?|coffee shops?|restaurants?|grocery stores?|"
    r"atms?|hospitals?|urgent care)\b",
    re.I,
)

_PREP = r"(?:in|for|at|near|around|by|of)"
# The recognizer writes a spoken zip as a number: "weather in 10,001" (2026-11-05 rig run). Accept "10,001" and "10 001".
_ZIP = re.compile(rf"\b{_PREP}\s+(\d{{2}}[, ]?\d{{3}})(?:-\d{{4}})?(?![\d,])", re.I)
_HOME = re.compile(r"\b(?:at|near|around|for|in)\s+(?:my\s+)?(?:home|house)\b", re.I)
_PREP_AT = re.compile(rf"\b{_PREP}\s+", re.I)
_PLACE_REST = re.compile(r"^([A-Za-z][A-Za-z.'\-]*(?:[ ,]+[A-Za-z][A-Za-z.'\-]*){0,5})\s*[?.!]*\s*$")
# Trailing words that are not part of a place name.
_TAIL = re.compile(
    r"(?:[ ,]+(?:right now|now|today|tonight|tomorrow|this (?:morning|afternoon|evening|week|weekend)|"
    r"please|thanks|thank you|on (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|"
    r"open now|open|nearby|like|is it|will it|going to|be))+$",
    re.I,
)
# A phrase starting with one of these is not a place ("in the area", "in my car", "in case of rain").
_NOT_PLACE_FIRST = {
    "the", "a", "an", "my", "our", "your", "this", "that", "these", "those", "here", "there", "town", "case",
    "general", "order", "time", "terms", "front", "back", "me", "us", "it", "them", "him", "her",
    "which", "what", "where", "when", "how", "any", "some", "every", "each", "all", "no", "on", "out",
    "about", "most", "least", "need", "fact", "short", "total", "area", "range", "reach", "walking",
    "driving", "like", "good", "bad", "best", "worst", "now", "today", "tomorrow", "tonight",
}


def needs_location(text: str | None) -> bool:
    return bool(text and _NEEDS.search(text))


def spoken_place(text: str | None) -> str | None:
    """
    The place named in the request, or None. A zip code, "City, State" / "City State" / "City",
    or HOME for "at home". Only requests that depend on location are read for a place, so
    "put it in the garage" never becomes one. The text returned is built from letters, digits
    and basic punctuation only.
    """
    if not text or not needs_location(text):
        return None
    t = text.strip()
    m = _ZIP.search(t)
    if m:
        return re.sub(r"[, ]", "", m.group(1))
    if _HOME.search(t):
        return HOME
    for pm in _PREP_AT.finditer(t):
        m = _PLACE_REST.match(t[pm.end():])
        if not m:
            continue
        raw = _TAIL.sub("", m.group(1)).strip(" ,")
        words = [w for w in re.split(r"[ ,]+", raw) if w]
        if not words or words[0].lower() in _NOT_PLACE_FIRST or len(raw) > 60:
            continue
        if "," in raw:  # "Austin, Texas": keep the comma between city and state
            city, _, rest = raw.partition(",")
            return f"{' '.join(city.split())}, {' '.join(rest.replace(',', ' ').split())}"
        return " ".join(words)
    return None


def parse_mode(value: str | None) -> str | None:
    v = (value or "").strip().lower()
    return v if v in MODES else None


def clean_label(value: str | None) -> str:
    """A fixed place's name from the phone: letters, digits and a few marks only, 40 characters."""
    s = re.sub(r"[^A-Za-z0-9 ,.'\-]", "", value or "")
    return " ".join(s.split())[:40]


def place_note(mode: str | None, text: str | None, has_location: bool) -> str | None:
    """
    The "[place]" line for this turn, or None when nothing needs saying. [has_location]: the
    turn carries a "[location]" line (a device fix or the fixed place). Only requests that
    depend on a place get a line.
    """
    if not needs_location(text):
        return None
    place = spoken_place(text)
    if place and place != HOME:
        return (f"[place] Spoken place: {place}. It replaces the phone's location for this request: look up "
                "that place and ignore any other position.")
    if place == HOME:
        if has_location and mode == "fixed":
            return "[place] \"At home\" means the fixed place in the [location] line."
        return "[place] They said home but no home place is set. Ask which place they mean, a zip code or a city and state."
    if has_location or mode is None:
        return None
    return ("[place] The phone sent no location for this request (their setting is "
            f"\"{mode}\", or the fix was too old). Ask which place they mean, a zip code or a city and state, "
            "and never guess one.")


def turn_lines(mode_header, source_header, label_header, raw_text, location_tag):
    """
    What this turn carries about place: (location line or None, place note or None).
    [location_tag] is the bridge's validated "[location] ..." line from x-location. A place
    spoken in the request replaces it (the position is dropped, not just outranked); the fixed
    place is marked as such, with its cleaned name.
    """
    from urllib.parse import unquote
    mode = parse_mode(mode_header)
    place = spoken_place(raw_text)
    loc = location_tag
    if place and place != HOME:
        loc = None
    if loc and (source_header or "").strip().lower() == "fixed":
        label = clean_label(unquote(label_header or ""))
        loc = f"{loc} [fixed place{': ' + label if label else ''}]"
    return loc, place_note(mode, raw_text, bool(loc))


# ---------------------------------------------------------------- the x-location header and log scrubbing

LOCATION_RE = re.compile(r"^(-?\d{1,2}(?:\.\d{1,7})?),(-?\d{1,3}(?:\.\d{1,7})?)((?:;(?:acc|age|hdg|spd)=\d{1,6}(?:\.\d)?)*)$")
LOCATION_KEYS = {"acc": (0, 100000), "age": (0, 600), "hdg": (0, 360), "spd": (0, 120)}


_LOC_PAIR = re.compile(r"-?\d{1,3}\.\d{3,}\s*,\s*-?\d{1,3}\.\d{3,}")
_LOC_KEYED = re.compile(r"""(?i)(\b(?:lat|latitude|lng|lon|long|longitude)\b["']?\s*[:=]\s*)-?\d{1,3}(?:\.\d+)?""")
_LOC_LINE = re.compile(r"\[location\] (-?\d{1,2}(?:\.\d+)?),(-?\d{1,3}(?:\.\d+)?)")
LOCATION_MASK = "<location>"


def location_of(text: str | None) -> tuple[float, float] | None:
    """The (lat, lon) of the "[location]" line in [text], or None. Used to know what to scrub from this turn's logs."""
    m = _LOC_LINE.search(text or "")
    return (float(m.group(1)), float(m.group(2))) if m else None


def redact_location(value, known: tuple[float, float] | None = None):
    """
    [value] (a string, or a list of them) with every coordinate replaced by "<location>", so
    nothing the bridge writes to disk holds where the phone was: a lat,lon pair, a keyed
    lat/lng number (a Maps tool call), and the turn's own numbers at any precision when [known]
    is given. The assistant's own session history on the server is not touched by this.
    """
    if isinstance(value, list):
        return [redact_location(v, known) for v in value]
    if not isinstance(value, str) or not value:
        return value
    out = _LOC_PAIR.sub(LOCATION_MASK, value)
    out = _LOC_KEYED.sub(lambda m: m.group(1) + LOCATION_MASK, out)
    if known:
        forms: set[str] = set()
        for v in known:
            for places in (5, 4, 3, 2):
                s = f"{abs(v):.{places}f}"
                forms.add(s)
                forms.add(s.rstrip("0").rstrip("."))
        forms = {f for f in forms if "." in f}
        if forms:
            pat = r"-?(?<![\d.])(?:" + "|".join(re.escape(f) for f in sorted(forms, key=len, reverse=True)) + r")(?!\d)"
            out = re.sub(pat, LOCATION_MASK, out)
    return out



def location_tag(header: str | None) -> str | None:
    """
    "[location] 40.69000,-74.04000 (±15 m, 20 s old)" from the app's x-location header
    ("lat,lon;acc=<m>;age=<s>" plus optional hdg=<deg>, spd=<m/s>), sent only while the user has
    turned on Share my location. Strict: numbers only, latitude and longitude in range, each key
    once from the known four, each within its range; anything else drops the whole header, so a
    header can never put text of its own into the turn. The line is built from the parsed
    numbers, never copied. Used for this turn only: nothing here stores it.
    """
    if not header or len(header) > 120:
        return None
    m = LOCATION_RE.match(header.strip())
    if not m:
        return None
    lat, lon = float(m.group(1)), float(m.group(2))
    if not (-90 <= lat <= 90 and -180 <= lon <= 180):
        return None
    got: dict[str, float] = {}
    for part in m.group(3).split(";")[1:]:
        key, _, val = part.partition("=")
        lo, hi = LOCATION_KEYS[key]
        if key in got or not (lo <= float(val) <= hi):
            return None
        got[key] = float(val)
    bits = []
    if "acc" in got:
        bits.append(f"±{round(got['acc'])} m")
    if "age" in got:
        bits.append(f"{round(got['age'])} s old")
    if "hdg" in got:
        bits.append(f"heading {round(got['hdg'])} degrees")
    if "spd" in got:
        bits.append(f"{got['spd']:.1f} m/s")
    return f"[location] {lat:.5f},{lon:.5f}" + (f" ({', '.join(bits)})" if bits else "")
