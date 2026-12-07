"""
Write mode and the undo window.

The app sends `x-write-mode: confirm` (ask before filing anything) or `x-write-mode: undo:5`
(file at once, and the user can say "undo" for 5 seconds). The bridge turns it into a
one-line tag for the model, `[write-mode] confirm` or `[write-mode] undo 10` (the 5 s slider plus 5 s grace), which the
takeanote skill reads. An absent or unreadable header means confirm: the safe choice.

The undo itself is the bridge's, not the model's, so it does not depend on the model
remembering anything. The skill files notes through its filenote.py, which leaves a record
(path, the text before, a hash of the text after, a time, the window) in the file named by
WAKELARK_UNDO_FILE. When the user says "undo" or "undo that" inside the window, the bridge
puts the file back, locally, without a model turn. If anything else changed the file since,
it leaves the file alone and says so. The bridge accepts "undo", "scratch that", "take it back"
and "revert", plus "cancel" and "never mind" for older phones (a current phone takes those two as
stop-listening, so they do not reach the server).

The window counts from the moment the reply to the turn has been produced (the bridge calls
restamp() then). The tag's number already includes UNDO_GRACE_S (see spoken_window), because the user hears the invitation only after the reply is
spoken; the window the assistant says is the window the bridge keeps. Undo only touches files inside the notes folder, and is off when none is configured.
"""
import hashlib
import json
import re
import time
from pathlib import Path

MIN_WINDOW, MAX_WINDOW = 1, 30
UNDO_GRACE_S = 5   # added to the window; with the 3 s floor in effective_window the user always gets 8 s or more
UNDO_FLOOR_S = 3
UNDO_PHRASE = re.compile(
    r"^\W*(?:(?:ok(?:ay)?|wait|no|hey)\W+)?(?:cancel|undo|scratch|never ?mind|take (?:it|that) back|revert)"
    r"(?:\s+(?:that|it|the (?:note|last (?:one|note))|please|the last one))*\W*$", re.I)


def parse(header: str | None) -> tuple[str, int]:
    """('confirm', 0) or ('undo', seconds). Seconds are clamped to 1..30; anything unreadable is confirm."""
    h = (header or "").strip().lower()
    if h == "confirm":
        return "confirm", 0
    m = re.fullmatch(r"undo:(\d{1,4})", h)
    if m:
        return "undo", max(MIN_WINDOW, min(MAX_WINDOW, int(m.group(1))))
    return "confirm", 0


def tag(header: str | None) -> str:
    """The note for the turn. Always present, so the latest tag is the truth (like the phone-commands tag)."""
    mode, n = parse(header)
    return "[write-mode] confirm" if mode == "confirm" else f"[write-mode] undo {spoken_window(n)}"


def is_undo_request(text: str) -> bool:
    """A short 'undo' / 'undo that' / 'scratch that'. Long sentences never match."""
    return len(text or "") <= 60 and bool(UNDO_PHRASE.match(text or ""))


def _sha(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def effective_window(window: float) -> float:
    return max(window, UNDO_FLOOR_S) + UNDO_GRACE_S


def spoken_window(window: int) -> int:
    """
    The one number (v54): the slider plus the floor and the grace, capped at MAX_WINDOW. The tag carries it, the
    assistant says it and files it as the record's window, and live_record counts exactly that long, so what the
    user is told is the time they really have. (It used to say the slider value and allow 5 s more.)
    """
    return int(min(MAX_WINDOW, effective_window(window)))


def restamp(undo_file: Path, since: float, now: float | None = None) -> bool:
    """
    Start the window now, for a record written at or after `since` (this turn's start). Called when
    the turn's reply is complete, so the window runs from the reply, not from the file write.
    """
    now = time.time() if now is None else now
    try:
        rec = json.loads(Path(undo_file).read_text())
        if not isinstance(rec, dict) or not isinstance(rec.get("ts"), (int, float)) or rec["ts"] < since:
            return False
        rec["ts"] = now
        tmp = Path(str(undo_file) + ".tmp")
        tmp.write_text(json.dumps(rec))
        tmp.replace(undo_file)
        return True
    except (OSError, ValueError):
        return False


def live_record(undo_file: Path, now: float | None = None) -> dict | None:
    now = time.time() if now is None else now
    try:
        rec = json.loads(Path(undo_file).read_text())
    except (OSError, ValueError):
        return None
    if not isinstance(rec, dict) or not isinstance(rec.get("path"), str):
        return None
    ts, window = rec.get("ts"), rec.get("window")
    if not isinstance(ts, (int, float)) or not isinstance(window, (int, float)) or window <= 0:
        return None
    return rec if 0 <= now - ts <= window else None   # the record's window is already the spoken one (grace included)


def undo_last(undo_file: Path, allowed_root: Path | None, now: float | None = None) -> str | None:
    """
    Put back the file the last write changed, if its window is still open. Returns what to say,
    or None when there is nothing to undo (the caller then treats 'undo' as an ordinary turn).
    The record is consumed either way, so a second 'undo' is not an undo of the same write.
    The path must sit inside `allowed_root` (the notes folder); with no notes folder undo is off.
    """
    rec = live_record(undo_file, now)
    if rec is None:
        return None
    try:
        Path(undo_file).unlink()
    except OSError:
        pass
    if allowed_root is None:
        return "Undo is off because no notes folder is set."
    path = Path(rec["path"])
    try:
        path.resolve().relative_to(Path(allowed_root).resolve())
    except (ValueError, OSError):
        return "I could not undo that."
    after_sha = rec.get("after_sha")
    try:
        current = path.read_text() if path.exists() else None
    except (OSError, UnicodeDecodeError):
        return "I could not undo that."
    if current is None or _sha(current) != after_sha:
        return "That file changed since, so I left it as it is."
    try:
        if rec.get("existed") and isinstance(rec.get("before"), str):
            path.write_text(rec["before"])
        elif not rec.get("existed"):
            path.unlink()
        else:
            return "I could not undo that."
    except OSError:
        return "I could not undo that."
    return "Undone."
