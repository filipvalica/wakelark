"""
The time answer with a pinned (fixed) place. With "Location for the assistant" set to a fixed place the phone
sends that place on every turn, and "what time is it" used to be answered three ways across fresh conversations: the
phone's time only, both, or the pinned place only. The decision is code now: the pinned place's time first, and the
phone's own time added only when the two differ. The bridge looks up the place's time zone (the free forecast service
names it for any coordinates), works out both clock times and gives the model one "[time]" line holding the sentence
to say, so the wording does not depend on the model.

Pure apart from the injected `fetch`; table-tested. This file is shared unchanged by the public bridge and the owner's
private copy.
"""
from __future__ import annotations

import re
from datetime import datetime

from .turntext import _ZONE_ID, phone_now

FORECAST_URL = "https://api.open-meteo.com/v1/forecast"

# "what time is it", "what's the time", "current time", "time right now". "What time does the store open" is not a clock question.
_ASK = re.compile(
    r"\bwhat(?:'s| is)?\s+(?:the\s+)?(?:current\s+|local\s+)?time(?:\s+(?:is\s+it|it\s+is|now|right\s+now|please))?\s*[?.!]*\s*$|"
    r"\bwhat\s+time\s+(?:is\s+it|it\s+is)\b|\bcurrent\s+time\b|\b(?:got|have)\s+the\s+time\b|\btell\s+me\s+the\s+time\b|\btime\s+(?:is\s+it\s+)?right\s+now\b",
    re.I,
)
# A place spoken in the request ("what time is it in Tokyo") is the user's choice and beats the pin.
_SPOKEN_PLACE = re.compile(r"\btime\b(?:\s+is\s+it|\s+it\s+is)?\s+(?:in|at|for|over\s+in)\s+\S", re.I)
_FIXED = re.compile(r"\[fixed place(?:: ([^\]]*))?\]")

_zones: dict[tuple[float, float], str] = {}  # (lat, lon) rounded to 2 decimals -> IANA id; a pinned place never moves


def is_time_question(text: str | None) -> bool:
    t = (text or "").strip()
    return bool(t) and bool(_ASK.search(t)) and not _SPOKEN_PLACE.search(t)


def fixed_label(location_note: str | None) -> str | None:
    """None when the "[location]" line is not a pinned place; "" when it is one without a name."""
    m = _FIXED.search(location_note or "")
    return None if not m else (m.group(1) or "").strip()


def zone_for(lat: float, lon: float, fetch) -> str | None:
    """The IANA zone id at the coordinates (cached), or None when the lookup fails."""
    key = (round(lat, 2), round(lon, 2))
    if key in _zones:
        return _zones[key]
    try:
        data = fetch(FORECAST_URL, {"latitude": f"{lat:.4f}", "longitude": f"{lon:.4f}", "current": "temperature_2m", "timezone": "auto", "forecast_days": 1})
        zid = str((data or {}).get("timezone") or "").strip()
        if not (zid and len(zid) <= 40 and _ZONE_ID.match(zid)):
            return None
        from zoneinfo import ZoneInfo
        ZoneInfo(zid)  # raises when the server has no such zone
    except Exception:  # noqa: BLE001  (offline, source down, unknown id)
        return None
    _zones[key] = zid
    return zid


def clock(dt: datetime, hour24: bool) -> str:
    """"3:41 PM" or "15:41"."""
    return dt.strftime("%H:%M") if hour24 else f"{dt.hour % 12 or 12}:{dt.minute:02d} {'AM' if dt.hour < 12 else 'PM'}"


def sentence(place: str, there: datetime, here: datetime, hour24: bool = False) -> str:
    """
    The fixed wording. The pinned place first; the phone's time only when its UTC offset differs, with the weekday on
    either when the dates differ. [there] and [here] are the same instant in the two zones.
    """
    name = place or "your pinned place"
    if there.utcoffset() == here.utcoffset():
        return f"It is {clock(there, hour24)} in {name}."
    differ = there.date() != here.date()
    a = f"{clock(there, hour24)} on {there.strftime('%A')}" if differ else clock(there, hour24)
    b = f"{clock(here, hour24)} on {here.strftime('%A')}" if differ else clock(here, hour24)
    return f"It is {a} in {name}, and {b} where you are."


def time_note(raw_text: str | None, location: tuple[float, float] | None, location_note: str | None, tz_header: str | None,
              hour24: bool, fetch, now: datetime | None = None) -> str | None:
    """
    The "[time]" line for a clock question with a pinned place, or None (not a clock question, no pin, a place named in the
    request). Without a zone for the pin the line says so, in fixed words, instead of leaving it to the model.
    """
    label = fixed_label(location_note)
    if label is None or location is None or not is_time_question(raw_text):
        return None
    from zoneinfo import ZoneInfo
    base = now or datetime.now().astimezone()
    here = phone_now(tz_header, base)
    name = label or "your pinned place"
    zone = zone_for(location[0], location[1], fetch)
    if zone is None:
        say = f"It is {clock(here, hour24)} where you are. I could not check the time in {name}."
    else:
        say = sentence(label, base.astimezone(ZoneInfo(zone)), here, hour24)
    return ("[time] The user asked the time and has a pinned place. Say exactly this sentence and nothing more unless they ask "
            f"(it is already in their 12 or 24 hour format): {say}")
