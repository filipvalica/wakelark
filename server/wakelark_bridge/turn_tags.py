"""
The short tags the bridge adds to a turn from the app's request headers.

Each function reads one header and returns one line for the turn, or None when there is
nothing to say: the phone's live timers (x-app-timers), the phone commands switched off
(x-phone-commands-off), reminders kept by the server (x-reminder-delivery), and time, unit
and reply length preferences (x-prefs). Each header is parsed strictly, so it cannot put
text of its own into the turn. No module state: the bridge passes in what each one needs.
"""
import re

from . import replylength
from .inbox import note_safe

def timers_tag(header: str | None, text: str) -> str | None:
    """
    The phone's live timer list (x-app-timers: "name|secondsLeft;..." or "none") as one line.
    Without it the model guessed timer state and was wrong four times in ten minutes
    (2026-10-25). Attached when timers run, or when the user mentions timers.
    """
    if header is None:
        return None
    items = []
    for part in header.split(";"):
        name, _, secs = part.partition("|")
        if not secs.isdigit():
            continue
        s = int(secs)
        left = f"{s} seconds" if s < 120 else f"about {round(s / 60)} minutes"
        items.append(f"{note_safe(name)}, {left} left")
    if not items and not re.search(r"\b(timers?|reminders?|alarms?)\b", text, re.I):
        return None
    return "[Phone timers, live from the app: " + ("; ".join(items) if items else "none running") + "]"


COMMAND_ID = re.compile(r"^[a-z][a-z0-9_]{0,23}$")
COMMANDS_OFF_MAX = 20


def commands_off(header: str | None) -> list[str]:
    """
    The phone commands the user switched off in the app (x-phone-commands-off: comma-separated
    ids such as "media,timers"). Ids are the app's, not a list kept here, because the app adds
    commands; each is cleaned to lower-case letters, digits and underscores so a header cannot
    carry anything but a name into the turn. Absent or empty means none are off.
    """
    if not header:
        return []
    out: list[str] = []
    for part in header.split(","):
        cid = part.strip().lower()
        if COMMAND_ID.match(cid) and cid not in out:
            out.append(cid)
    return out[:COMMANDS_OFF_MAX]


def commands_tag(header: str | None) -> str | None:
    """
    "[Phone commands off: media, timers]" for this turn, or None when nothing is off. Like the
    timers tag it is attached to every turn it applies to, so the latest tag is the truth and a
    turn with no tag means none are off (a command switched back on stops being listed).
    """
    off = commands_off(header)
    return "[Phone commands off: " + ", ".join(off) + "]" if off else None


def reminder_note(header: str | None, hook: str) -> str | None:
    """
    The note for reminders kept by the server (x-reminder-delivery: server, the app's
    "Reminders: through the server"). With a hook configured (WAKELARK_REMIND_HOOK) it tells
    the model to run the hook with the ISO time and the text; without one it tells the model to
    say so. None for the default, reminders on the phone: the model then answers with
    [[do: remind me at 5 pm to call Sam]] and the phone sets it.
    """
    if (header or "").strip().lower() != "server":
        return None
    if not hook:
        return ("[Reminders via the server: the app is set to keep reminders on the server, but no reminder hook is "
                "set up here. Say so in one sentence and offer to note it instead. Do not use [[do: remind ...]].]")
    return ("[Reminders via the server: do not use [[do: remind ...]]. To set a reminder, work out the local date and "
            f"time from the time tag, then run this with Bash: {hook} '<ISO 8601 local time, e.g. 2026-10-29T17:00>' "
            "'<reminder text>'. The text goes in single quotes with no single quote inside it. Confirm in one short "
            "sentence, saying the time. If the hook fails, say so.]")

PREFS_ALLOWED = {"time": ("12h", "24h"), "units": ("metric", "imperial"), "length": replylength.IDS}


def prefs_tag(header: str | None) -> str | None:
    """
    "[prefs] time=12h units=imperial" from the app's x-prefs header ("time=12h|24h;units=metric|imperial;length=<replylength.IDS>"),
    so the model writes times and units the way the user reads them. Strict allowlist: only the
    keys in PREFS_ALLOWED with their known values pass, first occurrence wins, anything else is ignored,
    so a header can never put text of its own into the turn. None when nothing valid is left.
    """
    if not header or len(header) > 200:
        return None
    got: dict[str, str] = {}
    for part in header.split(";"):
        key, _, val = part.partition("=")
        key, val = key.strip().lower(), val.strip().lower()
        if key in PREFS_ALLOWED and key not in got and val in PREFS_ALLOWED[key]:
            got[key] = val
    return "[prefs] " + " ".join(f"{k}={got[k]}" for k in PREFS_ALLOWED if k in got) if got else None
