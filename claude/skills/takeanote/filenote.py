#!/usr/bin/env python3
"""
filenote.py: the one place the takeanote skill writes. Standard library only.

  filenote.py topics                         list the topic folders (style "topic")
  filenote.py add --kind note|task --text "buy milk" [--topic garden] [--window 5] [--dry-run]

Reads WAKELARK_NOTES_DIR and WAKELARK_NOTES_STYLE (daily | topic) from the environment; the
bridge sets them from its .env. Prints one line saying where the text went, e.g.
"Filed under garden." or "Filed in today's notes.", which the skill reads back.

  daily style : NOTES_DIR/YYYY-MM-DD.md, a line "- 14:05 the text" under "## Notes"
  topic style : NOTES_DIR/<topic>/notes.md, a line "- 2026-10-29 14:05 the text"
  tasks       : always the daily note NOTES_DIR/YYYY-MM-DD.md, "- [ ] the text" under "## Tasks"

--window N (seconds) leaves an undo record in WAKELARK_UNDO_FILE so the bridge can take the
write back when the user says "undo" (see server/wakelark_bridge/writemode.py).
It never writes outside the notes folder and never overwrites: it adds one line.
"""
import argparse
import hashlib
import json
import os
import re
import sys
import time
from datetime import datetime
from pathlib import Path

MAX_TEXT = 600
MAX_BACKUP = 1_000_000


def clean_text(s: str) -> str:
    s = " ".join((s or "").split())
    s = re.sub(r"^(?:[-*+](?:\s+|$)|\[[ xX]\](?:\s+|$))+", "", s)
    return s[:MAX_TEXT].strip()


def slug(topic: str) -> str:
    """A safe folder name: letters, digits, spaces and hyphens, lower case, no leading dots or slashes."""
    t = re.sub(r"[^a-z0-9 -]", "", (topic or "").lower()).strip(" -")
    return re.sub(r"\s+", "-", t)[:40]


def insert_in_section(text: str, heading: str, line: str) -> str:
    """Add `line` at the end of the '## heading' section, creating the section at the end if missing."""
    lines = text.split("\n")
    start = next((i for i, l in enumerate(lines) if l.strip().lower() == f"## {heading}".lower()), None)
    if start is None:
        base = text.rstrip("\n")
        return (base + "\n\n" if base else "") + f"## {heading}\n{line}\n"
    end = next((i for i in range(start + 1, len(lines)) if lines[i].startswith("## ")), len(lines))
    at = end
    while at > start + 1 and lines[at - 1].strip() == "":
        at -= 1
    lines.insert(at, line)
    out = "\n".join(lines)
    return out if out.endswith("\n") else out + "\n"


def plan(notes_dir: Path, style: str, kind: str, text: str, topic: str | None, now: datetime):
    """(path, new_file_text_fn, spoken_destination). Pure apart from reading existing topic folders."""
    day = now.strftime("%Y-%m-%d")
    if kind == "task":
        return notes_dir / f"{day}.md", ("Tasks", f"- [ ] {text}"), "in today's tasks"
    if style == "topic":
        t = slug(topic or "") or "inbox"
        return notes_dir / t / "notes.md", (None, f"- {day} {now.strftime('%H:%M')} {text}"), f"under {t.replace('-', ' ')}"
    return notes_dir / f"{day}.md", ("Notes", f"- {now.strftime('%H:%M')} {text}"), "in today's notes"


def topics(notes_dir: Path) -> list[str]:
    try:
        return sorted(p.name for p in notes_dir.iterdir() if p.is_dir() and not p.name.startswith("."))
    except OSError:
        return []


def apply(path: Path, section: str | None, line: str, notes_dir: Path):
    """Write the line; return (before_text_or_None, after_text)."""
    root = notes_dir.resolve()
    target = path.resolve()
    try:
        target.relative_to(root)
    except ValueError:
        raise SystemExit("refusing to write outside the notes folder")
    before = target.read_text() if target.exists() else None
    if section:
        after = insert_in_section(before or "", section, line)
    else:
        base = before if before is not None else ""
        after = base + ("" if base == "" or base.endswith("\n") else "\n") + line + "\n"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(after)
    return before, after


def record_undo(undo_file: str, path: Path, before: str | None, after: str, window: int) -> bool:
    if window <= 0 or not undo_file or (before is not None and len(before) > MAX_BACKUP):
        return False
    rec = {"path": str(path.resolve()), "existed": before is not None, "before": before,
           "after_sha": hashlib.sha256(after.encode()).hexdigest(), "ts": time.time(), "window": window}
    Path(undo_file).parent.mkdir(parents=True, exist_ok=True)
    Path(undo_file).write_text(json.dumps(rec))
    return True


def main(argv=None, env=None, now=None) -> int:
    env = os.environ if env is None else env
    ap = argparse.ArgumentParser(prog="filenote.py")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("topics")
    a = sub.add_parser("add")
    a.add_argument("--kind", choices=("note", "task"), default="note")
    a.add_argument("--text", required=True)
    a.add_argument("--topic")
    a.add_argument("--window", type=int, default=0)
    a.add_argument("--dry-run", action="store_true")
    args = ap.parse_args(argv)
    nd = env.get("WAKELARK_NOTES_DIR", "").strip()
    if not nd:
        print("WAKELARK_NOTES_DIR is not set. Set it in the server .env and restart the bridge.", file=sys.stderr)
        return 2
    notes_dir = Path(nd).expanduser()
    style = env.get("WAKELARK_NOTES_STYLE", "daily").strip().lower() or "daily"
    if args.cmd == "topics":
        print("\n".join(topics(notes_dir)))
        return 0
    text = clean_text(args.text)
    if not text:
        print("nothing to file", file=sys.stderr)
        return 2
    path, (section, line), where = plan(notes_dir, style, args.kind, text, args.topic, now or datetime.now())
    if args.dry_run:
        print(f"Would file {where}: {path}")
        return 0
    before, after = apply(path, section, line, notes_dir)
    window = max(0, min(30, args.window))
    undoable = record_undo(env.get("WAKELARK_UNDO_FILE", ""), path, before, after, window)
    print(f"Filed {where}." + (f" Undo window {window} seconds." if undoable else ""))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
