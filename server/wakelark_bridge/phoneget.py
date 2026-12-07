"""
`python -m wakelark_bridge get [--phone NAME] <group> [words]`: what the assistant reads from a phone's stored state, the
alerts outbox and the phone's log. The one read the voice prompt teaches ({phone_get}); plain text, at most 40 lines.

Contacts and messages are never stored on the server: for those it says how to ask the phone (a [[do: get ...]] tag).
Every value came from the phone or from a script, so each is one line without square brackets and capped.
"""
import re
import time
from datetime import datetime
from pathlib import Path

from . import alerts, inbox, phonestate
from .placetime import clock

GROUPS = ("alarms", "timers", "settings", "apps", "actions", "log", "alerts", "prefs", "contacts", "messages")
MAX_LINES = 40
ROW_CHARS = 160
# group -> (share key in the state document, Settings label shown when it is off)
GATED = {"alarms": ("alarms", "Alarms and timers"), "timers": ("alarms", "Alarms and timers"), "settings": ("settings", "Settings"),
         "contacts": ("contacts", "Contacts"), "messages": ("messages", "Messages"),
         "actions": ("actions", "Phone actions and log"), "log": ("actions", "Phone actions and log")}


_UPLOAD_PHONE = re.compile(r"(?: phone=(\S+))?$")  # the end of an upload header; the phone's name is the last thing on it


def _t(x) -> str:
    return phonestate.safe_text(x, ROW_CHARS)


def _gate(group: str, doc: dict) -> str | None:
    """The one line to print instead of the data, or None when the group may be read."""
    key, label = GATED.get(group, (None, ""))
    if key is None:
        return None
    share = doc.get("share")
    if not isinstance(share, dict):
        # An app before v0.79 sends no share block: the older groups it did send are shown as they are.
        old_sends = {"settings": "settings", "actions": "recent_actions", "log": "recent_actions"}.get(group)
        if old_sends and old_sends in doc:
            return None
        if old_sends == "recent_actions":  # an older app sends it only while the setting is on
            return f"{group}: not shared. The user can turn it on in Settings, Privacy, {label}."
        return f"{group}: the app on this phone does not send {group} yet; it needs v0.79 or later."
    on = share.get(key)
    if key == "messages":
        on = on in ("ask", "always")
    if not on:
        return f"{group}: not shared. The user can turn it on in Settings, Privacy, {label}."
    return None


def _when(doc: dict, h24: bool) -> str:
    try:
        return clock(datetime.fromisoformat(str(doc.get("updated_at"))), h24)
    except ValueError:
        return "unknown"


def _alarm_time(hhmm: str, h24: bool) -> str:
    try:
        return clock(datetime.strptime(hhmm, "%H:%M"), h24)
    except ValueError:
        return _t(hhmm)


def _left(secs: int) -> str:
    return f"{secs} seconds" if secs < 120 else f"about {round(secs / 60)} minutes"


def _rows(group: str, doc: dict, words: str, h24: bool, now: float) -> list[str]:
    if group == "alarms":
        out = []
        for a in doc.get("alarms") or []:
            if not isinstance(a, dict):
                continue
            bits = [_alarm_time(str(a.get("time", "")), h24)]
            if a.get("repeat"):
                bits.append(_t(a["repeat"]))
            elif a.get("date"):
                bits.append(f"on {_t(a['date'])}")
            if a.get("label"):
                bits.append(f"({_t(a['label'])})")
            bits.append("on" if a.get("on", True) else "off")
            out.append(" ".join(bits))
        return out or ["no alarms set"]
    if group == "timers":
        out = []
        for t in doc.get("timers") or []:
            if isinstance(t, dict) and isinstance(t.get("ends"), (int, float)) and t["ends"] > now:
                out.append(f"{_t(t.get('name') or 'timer')}, {_left(int(t['ends'] - now))} left")
        return out or ["no timers running"]
    if group == "settings":
        rows = [r for r in doc.get("settings") or [] if isinstance(r, dict)]
        if words:
            # The matcher wants a request shaped like a question about a setting; "setting" is the cue.
            rows, close = phonestate.match_settings_ex(rows, f"{words} setting")
        else:
            close = False
        out = [f"{_t(r.get('label'))} ({_t(r.get('page'))}) = {_t(r.get('value'))}" for r in rows]
        if close and len(out) > 1:
            out.insert(0, "close spellings of what was asked: with more than one, ask \"Did you mean <A> or <B>?\" and nothing else")
        if not out:
            return ["no setting matches those words"] if words else ["no settings in the stored state"]
        return out
    if group == "apps":
        allowed = set(doc.get("allowed_apps") or [])
        apps = [a for a in doc.get("apps") or [] if isinstance(a, dict)]
        if words:
            ws = [w for w in words.lower().split() if len(w) > 1]
            apps = [a for a in apps if any(w in str(a.get("label", "")).lower() for w in ws)]
            return [f"{_t(a.get('label'))}{' (you may open it)' if a.get('pkg') in allowed else ''}" for a in apps] or ["no installed app matches those words"]
        opens = [f"{_t(a.get('label'))} (you may open it)" for a in apps if a.get("pkg") in allowed]
        return opens + [f"{len(apps)} apps are installed; add words to look one up"]
    if group == "prefs":
        prefs = doc.get("prefs") if isinstance(doc.get("prefs"), dict) else {}
        perms = doc.get("permissions") if isinstance(doc.get("permissions"), dict) else {}
        out = [f"{_t(k)} = {_t(v)}" for k, v in prefs.items()]
        out += [f"permission {_t(k)}: {'yes' if v is True else 'no' if v is False else _t(v)}" for k, v in perms.items()]
        out.append(f"music app = {_t(doc.get('music_app') or 'not set')}; app version = {_t(doc.get('app_version') or 'unknown')}")
        # The two text boxes are already in the prompt; listed here so "what did I put in About me" has an answer.
        out += [f"{label} = {phonestate.safe_text(doc[k], phonestate.MAX_LONG)}" for k, label in
                (("personality", "personality"), ("about_me", "about me")) if doc.get(k)]
        return out
    return []


def _count(words: str, default: int) -> int:
    return min(int(words), MAX_LINES) if words.strip().isdigit() and int(words) > 0 else default


def _phone_log(log_dir: Path, phone: str, n: int) -> list[str]:
    """The last n lines of this phone's uploads in phone-diag.log (an upload header names its phone; older ones have none)."""
    try:
        text = (Path(log_dir) / "phone-diag.log").read_text(errors="replace")
    except OSError:
        return []
    lines: list[str] = []
    mine = False
    for ln in text.splitlines():
        if ln.startswith("--- upload "):
            mine = (_UPLOAD_PHONE.search(ln).group(1) or "") == phone
        elif mine:
            lines.append(_t(ln))
    return [x for x in lines if x][-n:]


def get_text(group: str, words: str, phone: str, log_dir: Path, alerts_file: Path | None = None, now: float | None = None) -> str:
    """The text `get` prints. phone is a phone name, or "" / "shared" / "local" for the single shared state."""
    now = time.time() if now is None else now
    if group not in GROUPS:
        return f'unknown group "{_t(group)}". Groups: {", ".join(GROUPS)}.'
    who = phone if phone and phone not in ("shared", "local") else "this phone"
    doc = phonestate.load_doc(log_dir, phone)
    if group == "alerts":
        if alerts_file is not None:
            alerts.configure(alerts_file, alerts.QUESTIONS, Path(log_dir), alerts.FAILURES_ONLY)
        rows = alerts.recent(int(now))[:_count(words, 20)]
        h24 = True if doc is None else (doc.get("prefs") or {}).get("time") != "12h"
        # The newest alert whole, so its steps or link can be read out (owner, 2026-12-02); older ones one capped row each.
        body = [f"{clock(datetime.fromtimestamp(a['ts']), h24)} {_t(a['source'])}: "
                f"{phonestate.safe_text(a['text'], alerts.MAX_TEXT if i == 0 else ROW_CHARS)}" for i, a in enumerate(rows)] or ["no alerts in the last 24 hours"]
        return "\n".join([f"alerts (from the alert outbox, as of {clock(datetime.fromtimestamp(now), h24)}):", *body])
    if doc is None:
        return f"{group}: no state from {who} yet. Add [[do: refresh phone state]] so the phone sends it."
    gate = _gate(group, doc)
    if gate:
        return gate
    h24 = (doc.get("prefs") or {}).get("time") != "12h"
    if group == "messages" and (doc.get("share") or {}).get("messages") == "always":
        # In this mode the texts are stored on the server, and the phone's own lookup has none to send.
        inbox.configure(Path(log_dir) / "inbox.jsonl", Path(log_dir) / "inbox-seen.json")
        body = inbox.inbox_search(words, phone, now) or ["no messages from the last 24 hours" + (" match those words" if words.strip() else "")]
    elif group in ("contacts", "messages"):
        ask = f"get {group} {_t(words)}".strip()
        return f"{group} are on the phone only. End your reply with [[do: {ask}]] and the phone sends the matching ones in a new message."
    elif group == "actions":
        rows = [r for r in doc.get("recent_actions") or [] if isinstance(r, dict)][-_count(words, 10):]
        body = [phonestate.action_line(r) for r in rows] or ["no phone commands recorded"]
    elif group == "log":
        body = _phone_log(log_dir, phone, _count(words, 30)) or ["no log lines from this phone"]
    else:
        body = _rows(group, doc, words.strip(), h24, now)
    head = f"{group} (from {who}, as of {_when(doc, h24)}):"
    more = [f"({len(body) - MAX_LINES + 1} more; add words to narrow)"] if len(body) > MAX_LINES else []
    return "\n".join([head, *body[:MAX_LINES - len(more)], *more])
