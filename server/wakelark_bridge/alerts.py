"""
Alerts for the phone: what the computer's own scripts want to tell you, picked up by the app.

Two optional sources, both off unless set in .env:
  WAKELARK_ALERTS_FILE    a JSON-lines outbox, one alert per line:
                          {"id", "ts", "source", "held", "text"}. Scripts append to it; POST
                          /v1/alerts/post appends to it too.
  WAKELARK_QUESTIONS_DIR  one JSON file per question with tappable answers
                          ({"qid", "text", "options": [{"label", "value"}], "expires_at", optional
                          "deliver_after", "sent_at" or "created", "source", "answer"}).
                          The phone's answer is written into the file, with "state": "answered";
                          whatever owns the question acts on it (the bridge does not run it).

The phone holds GET /v1/alerts open (a long poll) and confirms each alert it has shown with
POST /v1/alerts/ack, so an alert is shown once even across restarts. An alert marked "held"
(written during quiet hours) is not served before RELEASE_HOUR the next morning.
"""
import json
import logging
import os
import re
import tempfile
import threading
import time
from datetime import datetime, timedelta
from pathlib import Path

log = logging.getLogger("wakelark-bridge")
_warned_bad_questions: set[str] = set()

OUTBOX: Path | None = None
QUESTIONS: Path | None = None
ACKS: Path | None = None
FAILURES_ONLY = False  # WAKELARK_ALERTS_FAILURES_ONLY: serve the phone only the lines finding() keeps
RELEASE_HOUR = 8
WINDOW_S = 24 * 3600          # an alert not confirmed within a day is not served
ACK_KEEP_S = 8 * 24 * 3600
MAX_TEXT = 4000
POLL_STEP_S = 2.0
TRIM_BYTES = 256 * 1024  # the outbox is trimmed on post() once it passes this size
_GUARD = threading.Lock()


def configure(outbox: Path | None, questions: Path | None, log_dir: Path, failures_only: bool = False) -> None:
    global OUTBOX, QUESTIONS, ACKS, FAILURES_ONLY
    OUTBOX, QUESTIONS, ACKS, FAILURES_ONLY = outbox, questions, log_dir / "alerts-acked.json", failures_only


def enabled() -> bool:
    return OUTBOX is not None or QUESTIONS is not None


def release_at(ts: int) -> int:
    """The first RELEASE_HOUR (local time) after ts."""
    t = datetime.fromtimestamp(ts)
    r = t.replace(hour=RELEASE_HOUR, minute=0, second=0, microsecond=0)
    if r <= t:
        r += timedelta(days=1)
    return int(r.timestamp())


def _cached(cache: dict | None, key: str, path: Path, load):
    '''load() for path, reused while the file's mtime and size are unchanged. cache None: always load.'''
    if cache is None:
        return load()
    try:
        st = path.stat()
        sig = (st.st_mtime_ns, st.st_size)
    except OSError:
        sig = None
    hit = cache.get(key)
    if hit is None or hit[0] != sig or sig is None:
        hit = cache[key] = (sig, load())
    return hit[1]


def ack_path(bucket: str = "", run: str | None = None) -> Path:
    '''
    Each phone confirms for itself (v0.75). bucket is bridge.caller's answer: "" (no phone token: alerts-acked.json, as
    before), "shared" (WAKELARK_TOKEN), "local" (this machine) or a phone name from phones.json; a test run gets its own
    file. A bucket's first file starts as a copy of alerts-acked.json, so the first phone to get a token keeps what was
    already confirmed and misses nothing still open. The copy is linked into place, so it never overwrites an ack.
    '''
    if not bucket and not run:
        return ACKS
    p = ACKS.parent / "alerts-acked" / (f"{bucket}@{run}.json" if run else f"{bucket}.json")
    if not p.exists() and not run and ACKS.exists():
        p.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=p.parent, suffix=".seed")
        with os.fdopen(fd, "w") as f:
            f.write(ACKS.read_text())
        try:
            os.link(tmp, p)
        except FileExistsError:
            pass  # another request seeded it first: theirs stands
        finally:
            os.unlink(tmp)
    return p


def _acked(cache: dict | None = None, path: Path | None = None) -> dict[str, int]:
    path = path or ACKS
    return _cached(cache, "acks:" + str(path), path, lambda: _read_acks(path))


def _read_acks(path: Path | None = None) -> dict[str, int]:
    try:
        d = json.loads((path or ACKS).read_text())
        return {str(k): int(v) for k, v in d.items()} if isinstance(d, dict) else {}
    except (OSError, ValueError, TypeError, AttributeError):
        return {}


# With WAKELARK_ALERTS_FAILURES_ONLY on, the phone gets system and cron failures only, the finding line:
# never task notes, test counts or "X ran". The outbox keeps every line; this is applied when serving,
# and not to the assistant's on-request read (recent). UPS and phone-answer alerts always pass, and so does a
# line written with "direct": true (a message sent to the user on purpose, not a status line).
ALWAYS_SOURCES = ("answer",)
ALWAYS_WORDS = re.compile(r"(?<![a-z])ups")  # starts a word: "corsair-ups", "upssched"; not "backups" or "groups"
MAX_FINDING = 200
# Task-note and test-count shapes: dropped even with a failure word. Plain "ran", "clean" and "note" are not here: "backup ran but failed" is read.
_NOISE = re.compile(r"tests? (green|pass)|\d+ tests?\b|checker|task closed|attack pass|success", re.I)
_FAILURE = re.compile(r"\b(fail(ed|s|ing|ure)?|errors?|blocked|crash(ed)?|down|offline|unreachable|timed? out|timeout|stuck|stalled|"
                      r"denied|not launched|exit(ed)? (code )?[1-9]|rc=[1-9]|traceback|dead|full|no space|shutdown|on battery)\b", re.I)


def finding(source: str, text: str) -> str | None:
    """The line the phone should read for an outbox alert, or None when it is not a system failure."""
    line = next((ln.strip() for ln in text.splitlines() if ln.strip()), "")
    if not line:
        return None
    src = source.lower()
    if src in ALWAYS_SOURCES or ALWAYS_WORDS.search(src):
        return line[:MAX_FINDING]
    if _NOISE.search(line) or not _FAILURE.search(line):
        return None
    return line[:MAX_FINDING]


def _outbox_rows(whole: bool = False) -> list[tuple]:
    """(id, shown-at, source, finding) for every readable outbox line the phone may read; time is applied later.
    whole: every line, for the assistant's on-request read (the failure filter is for what is spoken unasked).
    The text served is the whole alert; the filter judges its first line (finding)."""
    out = []
    try:
        lines = OUTBOX.read_text(errors="replace").splitlines()
    except OSError:
        return []
    for line in lines:
        try:
            r = json.loads(line)
            ts, aid, text = int(r["ts"]), str(r["id"]), str(r["text"]).strip()
            shown = release_at(ts) if r.get("held") else ts
        except (ValueError, KeyError, TypeError, OverflowError, OSError):
            continue
        src = str(r.get("source", ""))[:80]
        filtered = FAILURES_ONLY and not whole and r.get("direct") is not True
        found = text[:MAX_TEXT] if text and (not filtered or finding(src, text) is not None) else None
        if found is not None:
            out.append((aid, shown, src, found, r.get("run")))
    return out


def _outbox(now: int, cache: dict | None = None, whole: bool = False) -> list[dict]:
    if OUTBOX is None:
        return []
    out = []
    for aid, shown, src, found, run in (_outbox_rows(True) if whole else _cached(cache, "outbox", OUTBOX, _outbox_rows)):
        if shown > now or now - shown > WINDOW_S:
            continue
        out.append({"id": aid, "ts": shown, "source": src, "text": found, "run": run})
    return out


def _question_files():
    if QUESTIONS is None or not QUESTIONS.is_dir():
        return []
    return sorted(QUESTIONS.glob("*.json"))


def _load_question(path: Path) -> dict | None:
    try:
        r = json.loads(path.read_text())
        return r if isinstance(r, dict) and r.get("qid") and isinstance(r.get("options"), list) else None
    except (OSError, ValueError):
        return None


def _questions(now: int, cache: dict | None = None) -> list[dict]:
    out = []
    for p in _question_files():
        r = _cached(cache, "q:" + p.name, p, lambda p=p: _load_question(p))
        if r is None or r.get("answer") is not None:
            continue
        try:
            if int(r.get("expires_at") or 0) <= now:
                continue
            due = r.get("deliver_after")
            if due is not None and int(due) > now:
                continue
            ts = int(due or r.get("sent_at") or r.get("created") or now)
            if now - ts > WINDOW_S:
                continue
            labels = [str(o.get("label", ""))[:40] for o in r["options"] if isinstance(o, dict)]
            out.append({"id": "q-" + str(r["qid"]), "qid": str(r["qid"]), "ts": ts, "source": str(r.get("source", ""))[:80],
                        "text": str(r.get("text", "")).strip()[:MAX_TEXT], "options": labels, "run": r.get("test_run")})
        except (ValueError, TypeError, OverflowError):
            if p.name not in _warned_bad_questions:
                _warned_bad_questions.add(p.name)
                log.warning("alerts: skipped the malformed question file %s", p.name)
    return out


def pending(now: int | None = None, cache: dict | None = None, bucket: str = "", run: str | None = None) -> list[dict]:
    """
    Alerts and open questions this phone has not confirmed, oldest first. A cache dict reuses files unchanged since the
    last call. An item posted during a rig run (its "run") goes only to a poll from that run, and a poll from a run
    sees nothing else: rig questions stay off the owner's phone and the owner's alerts off the rig's.
    """
    now = int(time.time()) if now is None else now
    acked = _acked(cache, ack_path(bucket, run))
    items = [{k: v for k, v in a.items() if k != "run"} for a in _outbox(now, cache) + _questions(now, cache)
             if a["id"] not in acked and a.get("run") == run]
    return sorted(items, key=lambda a: a["ts"])


def recent(now: int | None = None) -> list[dict]:
    """What the assistant may read back on request: every outbox alert of the last 24 h, not only the failures the phone
    speaks unasked (owner, 2026-11-29: the assistant can read the server anyway), newest first. Not per phone, not ack-filtered."""
    now = int(time.time()) if now is None else now
    return sorted((a for a in _outbox(now, whole=True) if a.get("run") is None), key=lambda a: -a["ts"])


def wait(seconds: float, now_fn=time.time, sleep=time.sleep, bucket: str = "", run: str | None = None) -> list[dict]:
    """The long poll: return as soon as something is pending, or empty after `seconds`."""
    end = now_fn() + max(0.0, seconds)
    cache: dict = {}  # per poll: the first tick reads everything, later ticks re-read only files that changed
    while True:
        items = pending(int(now_fn()), cache, bucket, run)
        if items or now_fn() >= end:
            return items
        sleep(min(POLL_STEP_S, max(0.0, end - now_fn())))


def ack(ids, now: int | None = None, bucket: str = "", run: str | None = None) -> int:
    now = int(time.time()) if now is None else now
    ids = [str(i)[:40] for i in ids if isinstance(i, str)][:200]
    with _GUARD:
        path = ack_path(bucket, run)
        d = {k: v for k, v in _acked(path=path).items() if now - v < ACK_KEEP_S}
        for i in ids:
            d.setdefault(i, now)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(d))
        os.replace(tmp, path)
    return len(ids)


def _trim_outbox(now: int | None = None) -> None:
    """
    Once the outbox is big, drop lines too old to ever be served (a held one is served until a day after its release).
    Scripts append to this file without our lock, so it is rewritten in place (same inode, so a writer holding it
    open keeps landing in it), as bytes (no re-encoding of a line we cannot decode), and anything appended since the
    read is carried over before the file is cut.
    """
    now = int(time.time()) if now is None else now

    def keep(line: bytes) -> bool:
        try:
            ts = int(json.loads(line)["ts"])
            return now - ts <= 2 * WINDOW_S
        except (ValueError, KeyError, TypeError):
            return True  # not ours to judge: leave a line we cannot read

    try:
        if OUTBOX.stat().st_size < TRIM_BYTES:
            return
        with open(OUTBOX, "r+b") as f:
            data = f.read()
            lines = data.splitlines(keepends=True)
            kept = b"".join(ln for ln in lines if keep(ln))
            if len(kept) == len(data):
                return
            kept += f.read()  # a line a script appended while we worked
            if kept and not kept.endswith(b"\n"):
                kept += b"\n"
            f.seek(0)
            f.write(kept)
            f.truncate()
    except OSError:
        return


def post(text: str, source: str, held: bool = False, run: str | None = None) -> str | None:
    """Append one alert to the outbox (for senders on other machines). Returns its id, or None when off. `run`: posted by a rig run, for its phone only."""
    if OUTBOX is None:
        return None
    aid = os.urandom(6).hex()
    rec = {"id": aid, "ts": int(time.time()), "source": source[:80], "held": bool(held), "text": text[:MAX_TEXT]}
    line = json.dumps({**rec, "run": run} if run else rec)
    with _GUARD:
        OUTBOX.parent.mkdir(parents=True, exist_ok=True)
        with open(OUTBOX, "a") as f:
            f.write(line + "\n")
        _trim_outbox()
    return aid


def answer(qid: str, index: int, now: int | None = None) -> tuple[str, str]:
    """
    Record the phone's answer. First answer wins: a question already answered (on another
    device too) is not changed. Returns (status, label): ok, duplicate, expired or unknown.
    """
    now = int(time.time()) if now is None else now
    if QUESTIONS is None or not qid.isalnum() or len(qid) > 32:
        return "unknown", ""
    path = QUESTIONS / f"{qid}.json"
    with _GUARD:
        r = _load_question(path)
        if r is None:
            return "unknown", ""
        if r.get("answer") is not None:
            return "duplicate", str(r["answer"].get("label", "")) if isinstance(r["answer"], dict) else ""
        if int(r.get("expires_at") or 0) <= now:
            return "expired", ""
        if not isinstance(index, int) or not 0 <= index < len(r["options"]):
            return "unknown", ""
        opt = r["options"][index]
        if not isinstance(opt, dict):
            return "unknown", ""
        r["answer"] = {"index": index, "label": opt.get("label", ""), "value": opt.get("value"), "ts": now, "via": "phone"}
        r["state"] = "answered"
        tmp = path.with_suffix(".phone.tmp")
        tmp.write_text(json.dumps(r, indent=2))
        os.replace(tmp, path)
    return "ok", str(opt.get("label", ""))
