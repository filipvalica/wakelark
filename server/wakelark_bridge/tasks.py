"""
Tasks for the phone's Tasks screen and the voice "decisions round", from a plug-in source.

Exactly one source may be set in .env, neither means tasks are off:
  WAKELARK_TASKS_COMMAND  an executable adapter (a command line; arguments allowed). The bridge runs
                          `<cmd> list`   and reads {"tasks": [...]} on stdout,
                          `<cmd> note <id>`  with the note text on stdin,
                          `<cmd> done <id>`.
                          A non-zero exit is a refusal: its stderr is passed back and shown, never swallowed.
  WAKELARK_TASKS_FILE     a JSON file in the same shape, read and written directly (the reference source).
A task is {"id", "title", "status", "due" (ISO date or null), "priority" ("high"|"med"|"low"|null),
"waiting_on_you" (bool), "decision" (what is being asked, with options and default, or null), "updated" (ISO),
"last_note" (optional: the newest note's text, from a "notes" list of {"text"} when the source keeps one)}.

A request that carries the desk rig's x-test-run never reaches the real source: it gets a fixture file
(a per-run working copy of WAKELARK_TASKS_TEST_FILE, which is only a read-only seed).

The voice session reaches the same source through this file run as a script (`tasks.py list|note|done|confirm`):
a spoken write is first STAGED, and only `confirm` (run after the user's yes, in a later message) writes it.
Standard library only, no package imports, so it runs from any folder.
"""
from __future__ import annotations

import fcntl
import json
import os
import re
import shlex
import subprocess
import sys
import threading
import time
from datetime import datetime
from pathlib import Path

LIST_TIMEOUT_S = 15
WRITE_TIMEOUT_S = 20
PENDING_TTL_S = 600
ID_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")  # first char never "-", so an id cannot pass as an option
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}")
PRIORITIES = {"high": 0, "med": 1, "low": 2}
SORTS = ("due", "priority", "waiting", "updated")
_GUARD = threading.Lock()


class TaskError(Exception):
    """A refusal from the source; the message is what the caller shows or speaks."""


SEED = [
    {"id": "d1", "title": "Renew passport", "status": "open", "due": "2026-12-01", "priority": "high",
     "waiting_on_you": True, "decision": "Pay for expedited service or the standard queue? Options: expedited ($60 extra, 3 weeks), standard (8 weeks). Default: expedited.",
     "updated": "2026-11-18T09:00:00"},
    {"id": "d2", "title": "Choose a venue for the team dinner", "status": "blocked", "due": None, "priority": "med",
     "waiting_on_you": True, "decision": "Italian place or the barbecue place? Default: Italian.", "updated": "2026-11-19T16:30:00"},
    {"id": "d3", "title": "Service the lawn mower", "status": "open", "due": "2026-11-25", "priority": "low",
     "waiting_on_you": False, "decision": None, "updated": "2026-11-10T08:00:00"},
    {"id": "d4", "title": "Book the dentist", "status": "in_progress", "due": "2026-11-22", "priority": "med",
     "waiting_on_you": False, "decision": None, "updated": "2026-11-20T07:45:00"},
    {"id": "d5", "title": "Replace the hallway bulb", "status": "open", "due": None, "priority": None,
     "waiting_on_you": False, "decision": None, "updated": "2026-11-01T12:00:00"},
]


def clean(t) -> dict | None:
    """One task in the documented shape, or None when it has no id or is already finished."""
    if not isinstance(t, dict) or not ID_RE.fullmatch(str(t.get("id", ""))):
        return None
    status = str(t.get("status") or "open")[:20]
    if status.lower() in ("done", "closed", "cancelled"):
        return None
    due = str(t.get("due") or "")
    decision = str(t.get("decision") or "").strip()[:2000]
    return {"id": str(t["id"]), "title": str(t.get("title") or "(untitled)")[:200], "status": status,
            "due": due[:25] if DATE_RE.match(due) else None,
            "priority": t.get("priority") if t.get("priority") in PRIORITIES else None,
            "waiting_on_you": t.get("waiting_on_you") is True, "decision": decision or None,
            "updated": str(t.get("updated") or "")[:25] or None,
            "last_note": str(((t.get("notes") or [{}])[-1] or {}).get("text") or "")[:500] or None if isinstance(t.get("notes"), list) else None}


def sort_tasks(tasks: list[dict], by: str = "due") -> list[dict]:
    """The order the app offers: due date (none last), priority, waiting on you first, recently updated."""
    prio = lambda t: PRIORITIES.get(t["priority"], 3)
    due = lambda t: (t["due"] is None, t["due"] or "")
    if by == "updated":
        return sorted(tasks, key=lambda t: t["updated"] or "", reverse=True)
    keys = {"due": lambda t: (due(t), prio(t)), "priority": lambda t: (prio(t), due(t)),
            "waiting": lambda t: (not t["waiting_on_you"], due(t), prio(t))}
    return sorted(tasks, key=keys.get(by, keys["due"]))


def _write_atomic(path: Path, text: str) -> None:
    """A unique temp name then os.replace, so two writers (the bridge and a voice session's child) never share a temp file."""
    tmp = path.with_name(f"{path.name}.{os.getpid()}.{threading.get_ident()}.tmp")
    tmp.write_text(text)
    os.replace(tmp, path)


def test_copy(seed: Path, folder: Path, run: str) -> Path:
    """
    The working copy of the rig's fixture for one test run id, made on first use (a new run id starts again from the
    seed; the seed itself is never written). A missing seed falls back to the built-in invented tasks.
    """
    dest = folder / f"{run}.json"
    if not dest.exists():
        folder.mkdir(parents=True, exist_ok=True)
        try:
            text = seed.read_text()
            json.loads(text)
        except (OSError, ValueError):
            text = json.dumps({"tasks": SEED})
        _write_atomic(dest, text)
    return dest


class Source:
    """One task source: kind "command" (target is a command line), "file" (a path) or "test" (a rig working copy: a file that refuses Done on a task marked "refuse": true)."""

    def __init__(self, kind: str, target):
        self.kind, self.target = kind, target

    def list(self) -> list[dict]:
        if self.kind != "command":
            raw = self._read()
        else:
            try:
                raw = json.loads(self._run(["list"], None, LIST_TIMEOUT_S) or "null")
            except json.JSONDecodeError as e:
                raise TaskError(f"the task source did not return JSON ({e.msg})") from None
        rows = raw.get("tasks") if isinstance(raw, dict) else None
        if not isinstance(rows, list):
            raise TaskError('the task source did not return {"tasks": [...]}')
        return [t for t in map(clean, rows) if t]

    def note(self, tid: str, text: str) -> None:
        text = text.strip()
        if not text:
            raise TaskError("the note is empty")
        self._write("note", tid, text)

    def done(self, tid: str) -> None:
        self._write("done", tid, None)

    def _write(self, verb: str, tid: str, text: str | None) -> None:
        if not ID_RE.fullmatch(tid):
            raise TaskError("not a task id")
        if self.kind == "command":
            self._run([verb, tid], text, WRITE_TIMEOUT_S)
            return
        with _GUARD, open(f"{self.target}.lock", "w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)  # the bridge and a voice session's child both write this file
            raw = self._read()
            row = next((t for t in raw["tasks"] if isinstance(t, dict) and str(t.get("id")) == tid), None)
            if row is None:
                raise TaskError("no such task")
            if verb == "done" and self.kind == "test" and row.get("refuse"):
                raise TaskError("this task cannot be marked done (test fixture refusal)")
            row["updated"] = datetime.now().isoformat(timespec="seconds")
            if verb == "note":
                row.setdefault("notes", []).append({"ts": row["updated"], "text": text})
            else:
                row["status"] = "done"
            _write_atomic(Path(self.target), json.dumps(raw, indent=1))

    def _read(self) -> dict:
        try:
            raw = json.loads(Path(self.target).read_text())
        except (OSError, ValueError) as e:
            raise TaskError(f"cannot read the task file: {e}") from None
        if not isinstance(raw, dict) or not isinstance(raw.get("tasks"), list):
            raise TaskError('the task file is not {"tasks": [...]}')
        return raw

    def _run(self, args: list[str], stdin: str | None, timeout: int) -> str:
        try:
            p = subprocess.run(shlex.split(self.target) + args, input=stdin, capture_output=True, text=True, timeout=timeout)
        except subprocess.TimeoutExpired:
            raise TaskError(f"the task source did not answer in {timeout} seconds") from None
        except (OSError, ValueError) as e:
            raise TaskError(f"cannot run the task source: {e}") from None
        if p.returncode != 0:
            raise TaskError(p.stderr.strip()[:500] or f"the task source refused (exit {p.returncode})")
        return p.stdout


def env_source() -> Source | None:
    """The source the voice session was started with (the bridge sets these in its child environment)."""
    cmd, file = os.environ.get("WAKELARK_TASKS_COMMAND", "").strip(), os.environ.get("WAKELARK_TASKS_FILE", "").strip()
    kind = "test" if os.environ.get("WAKELARK_TASKS_KIND") == "test" else "file"  # the bridge marks a rig session's copy, so refusals are honoured
    return Source("command", cmd) if cmd else Source(kind, file) if file else None


# ---------------------------------------------------------------- the voice session's command line

def _state_prefix() -> Path:
    """The bridge gives each voice session its own state path (WAKELARK_TASKS_STATE): <prefix>.pending is the staged write, <prefix>.turn the user-turn counter."""
    return Path(os.environ.get("WAKELARK_TASKS_STATE") or Path.home() / ".wakelark-tasks")


def bump_turn(prefix: Path) -> int:
    """Called by the bridge at the start of every user turn of a session; returns the new count."""
    prefix.parent.mkdir(parents=True, exist_ok=True)
    f = prefix.with_name(prefix.name + ".turn")
    try:
        n = int(f.read_text()) + 1
    except (OSError, ValueError):
        n = 1
    _write_atomic(f, str(n))
    return n


def _turn(prefix: Path) -> int:
    try:
        return int(prefix.with_name(prefix.name + ".turn").read_text())
    except (OSError, ValueError):
        return 0


def main(argv=None) -> int:
    """
    tasks.py list [--sort due|priority|waiting|updated] [--waiting]   one JSON task per line
    tasks.py note <id> "<text>"   or   tasks.py done <id>     STAGE the write and print what to read back
    tasks.py confirm                                          write the staged change (only after the user's yes)
    tasks.py cancel                                           drop it
    """
    a, out, err = list(sys.argv[1:] if argv is None else argv), sys.stdout, sys.stderr
    src, prefix = env_source(), _state_prefix()
    pend = prefix.with_name(prefix.name + ".pending")
    if src is None:
        print("tasks are not set up on this server", file=err)
        return 2
    verb = a.pop(0) if a else ""
    try:
        if verb == "list":
            by = a[a.index("--sort") + 1] if "--sort" in a and a.index("--sort") + 1 < len(a) else "due"
            rows = sort_tasks(src.list(), by if by in SORTS else "due")
            for t in (r for r in rows if r["waiting_on_you"] or "--waiting" not in a):
                print(json.dumps(t), file=out)
            if "--waiting" not in a:  # the count from code: a model called the rest "waiting on you" (v72 rig, 2026-11-21); a waiting count here got merged into it
                print(f"COUNT: {len(rows)} tasks. After the first three, say there are {max(len(rows) - 3, 0)} more.", file=out)
        elif verb in ("note", "done") and a and (verb == "done" or len(a) > 1):
            if not ID_RE.fullmatch(a[0]):
                raise TaskError("not a task id")
            pend.parent.mkdir(parents=True, exist_ok=True)
            _write_atomic(pend, json.dumps({"verb": verb, "id": a[0], "text": " ".join(a[1:]).strip(), "ts": time.time(), "turn": _turn(prefix)}))
            what = f'this note: "{" ".join(a[1:]).strip()}"' if verb == "note" else "mark it done"
            print(f"STAGED, NOT SAVED. Read it back to the user in words ({what}) and ask them to confirm. Only after a "
                  "clear yes in their NEXT message, run: confirm (it refuses before then). If they say no or change it, run: cancel.", file=out)
        elif verb == "confirm":
            try:
                p = json.loads(pend.read_text())
            except (OSError, ValueError):
                raise TaskError("nothing is staged") from None
            if time.time() - p.get("ts", 0) > PENDING_TTL_S:
                pend.unlink(missing_ok=True)
                raise TaskError("the staged change expired; stage it again")
            if _turn(prefix) <= p.get("turn", 0):  # the user has not spoken since the staging: a yes cannot have been heard yet
                raise TaskError("not confirmed: wait for the user's answer in their next message, then run confirm")
            src.note(p["id"], p["text"]) if p["verb"] == "note" else src.done(p["id"])
            pend.unlink(missing_ok=True)
            print("saved", file=out)
        elif verb == "cancel":
            pend.unlink(missing_ok=True)
            print("dropped", file=out)
        else:
            print(main.__doc__, file=err)
            return 2
    except TaskError as e:
        print(str(e), file=err)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
