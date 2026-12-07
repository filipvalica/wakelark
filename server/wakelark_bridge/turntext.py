"""
Spoken repeats. On a turn that uses a tool the model often says a short lead-in
("Let me check that.") before the tool call and then answers after it; the app speaks both and the
answer opens by repeating the lead-in (3 of 90 turns on one drive).

LeadInFilter sits between the model's stream events and the bridge's emit(): a text block of at most
`cap` characters is held until the next event shows what follows it. If a tool call follows and more
text comes after the tool, the held lead-in is dropped. If the turn ends with nothing after the
tool, it is spoken at the end. A longer block is a real answer and streams at once, as before.

The file also holds the bridge's small text helpers for a turn: the phone's clock, the notice for a
lost conversation, the cut of a false "Logged:" at the start of a reply, and the assistant's name
from the app's header with the note that tells the model about a rename.
"""
import re
from urllib.parse import unquote_plus

from .inbox import note_safe

# Measured on one drive: the three turns with text on both sides of a tool call had first blocks of 212, 231 and 288
# characters (the model states its finding, runs a tool, then states it again). 320 covers them with margin; a reply this short
# is spoken when its block ends instead of per delta, so first audio is a second or two later. Set to 0 to turn the filter off.
LEAD_IN_CAP = 320


class LeadInFilter:
    def __init__(self, emit, cap: int = LEAD_IN_CAP):
        self._emit = emit
        self.cap = cap
        self.reply = ""            # what was actually sent, blocks separated by "\n"
        self.dropped: list[str] = []
        self._cur = ""             # the open text block while it is still held
        self._streaming = False    # the open block grew past cap and is going out live
        self._held: list[str] = []  # complete lead-in blocks followed by a tool call
        self._stop = None

    # -- output
    def _send(self, text: str, new_block: bool = False) -> None:
        if not text:
            return
        if new_block and self.reply:
            # Blocks arrive with no whitespace between them; without this the app's sentence splitter glues
            # "Let me check." onto the next answer.
            self._emit(" ")
            self.reply += "\n"
        self.reply += text
        self._emit(text)

    def _release_held(self) -> None:
        for h in self._held:
            self._send(h, new_block=True)
        self._held = []

    # -- events (the inner `event` of a stream_event line)
    def event(self, ev: dict) -> None:
        t = ev.get("type")
        if t == "content_block_start":
            block = ev.get("content_block", {})
            if block.get("type") == "tool_use":
                if self._cur and not self._streaming:
                    self._held.append(self._cur)  # a lead-in: held until we see whether text follows the tool
                self._cur, self._streaming = "", False
            elif block.get("type") == "text":
                self._settle_pending()
                self._cur, self._streaming = "", False
        elif t == "content_block_delta":
            delta = ev.get("delta", {})
            if delta.get("type") != "text_delta" or not delta.get("text"):
                return
            txt = delta["text"]
            if self._streaming:
                self._send(txt)
                return
            if self._held and txt.strip():
                # More text follows the tool call: the lead-in would be said twice.
                self.dropped.extend(self._held)
                self._held = []
            self._cur += txt
            if len(self._cur) > self.cap:
                # Longer than a lead-in: a real answer, stream it.
                self._streaming = True
                self._release_held()
                self._send(self._cur, new_block=True)
                self._cur = ""
        elif t == "message_delta":
            self._stop = (ev.get("delta") or {}).get("stop_reason")
        elif t == "message_stop":
            # A message that ends in a tool call is not the end of the turn: the answer comes in the next one.
            if self._stop != "tool_use":
                self.finish()
            self._stop = None

    def _settle_pending(self) -> None:
        """A short block ended and another text block starts with no tool between: the first was an answer, say it."""
        if self._cur and not self._streaming:
            self._send(self._cur, new_block=True)
        self._cur = ""

    def finish(self) -> None:
        """End of the turn: whatever is still held was the answer (or the only words), so it is spoken now."""
        self._release_held()
        if self._cur and not self._streaming:
            self._send(self._cur, new_block=True)
        self._cur, self._streaming = "", False


# ---------------------------------------------------------------- the phone's clock

import re as _re
from datetime import datetime as _dt

_ZONE_ID = _re.compile(r"^[A-Za-z][A-Za-z0-9_+-]*(?:/[A-Za-z0-9_+-]+){0,2}$")


def phone_now(tz_header: str | None, now: "_dt | None" = None) -> "_dt":
    """
    The current time in the phone's zone (the `x-timezone` header, an IANA id), else the server's local time.
    The server used to stamp its own clock on every turn, so a phone in another zone was told the wrong time.
    An id the server does not know falls back quietly.
    """
    base = now or _dt.now().astimezone()
    zid = (tz_header or "").strip()
    if zid and len(zid) <= 40 and _ZONE_ID.match(zid):
        try:
            from zoneinfo import ZoneInfo
            return base.astimezone(ZoneInfo(zid))
        except Exception:  # noqa: BLE001  (unknown id, no tz database)
            pass
    return base


def time_stamp(tz_header: str | None, now: "_dt | None" = None, twelve: bool = False) -> str:
    """
    The `[Thu 29 Oct 13:44]` prefix of a turn, in the phone's zone; `[Thu 29 Oct 1:44 PM]` when the user reads 12-hour
    time, so the model never converts (it answered 19:06 as "six oh six in the evening").
    """
    from .placetime import clock  # placetime imports this module
    t = phone_now(tz_header, now)
    return f"[{t.strftime('%a %d %b')} {clock(t, not twelve)}]"


# ---------------------------------------------------------------- a lost conversation

LOST_SESSION_CHAT_LINE = "New conversation"


def lost_session_notice() -> dict:
    """
    The SSE data of a chat-only line (event `response.wakelark_notice`): the phone shows it in the transcript and does
    not speak it. Sent when a request names a conversation this server no longer has (never seen, or its transcript was
    purged), so the user can tell the assistant has lost the thread. An older app ignores `response.*` events it does not know.
    """
    return {"type": "response.wakelark_notice", "chat": LOST_SESSION_CHAT_LINE}


# ---------------------------------------------------------------- false log claims and the assistant's name

LEADING_LOG = re.compile(r"^\s*(?:Logged|Noted)\b[:,.!]?\s*")
UNBACKED = re.compile(r"\b(?:logged|noted|i(?:'ve| have) (?:added|written|recorded)|added (?:it|that) to the (?:improvement )?log|i'll log)\b", re.I)


def strip_false_log(s: str) -> str:
    """
    Cut a leading "Logged:"/"Noted." from a spoken reply. The prompt forbids it and small
    models kept doing it with no tool call (2026-10-25), so the user heard that something was
    written down when nothing was. Mid-reply claims are only flagged in turns.jsonl.
    """
    out = LEADING_LOG.sub("", s, count=1)
    return out[:1].upper() + out[1:] if out != s else s


NAME_WORD = re.compile(r"^[^\W\d_]+(?:'[^\W\d_]+)*$")


def assistant_name(header: str | None) -> str | None:
    """
    The assistant's name from the app's x-assistant-name header (percent-encoded), cleaned
    the way the app cleans it: 1-3 words of letters and apostrophes, at most 30 characters.
    None when absent or not a name, which means "no change": an older build must not rename.
    """
    if not header:
        return None
    s = re.sub(r"\s+", " ", unquote_plus(header).replace("’", "'")).strip()
    words = s.split(" ")
    if not s or len(s) > 30 or len(words) > 3 or not all(NAME_WORD.match(w) for w in words):
        return None
    return s


def name_change_note(sess, name: str | None) -> str | None:
    """
    "[name] You are now called X." for the next turn when the name changed while the
    session's process runs: the process keeps the system prompt it started with, and a
    restart for a rename would cost the warm cache. A process started later gets the name in
    its prompt. Does not change sess: Handler._respond commits the name under the session lock, right
    before the turn goes in, so a turn that fails earlier never records an untold rename.
    """
    if name is None or name == sess.assistant_name:
        return None
    return f"[name] You are now called {note_safe(name)}. Answer to that name from now on." if sess.alive() else None
