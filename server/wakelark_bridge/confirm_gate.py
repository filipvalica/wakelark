#!/usr/bin/env python3
"""
Optional hook: a Claude Code PreToolUse hook that blocks changes until the user says yes.

WHY in code and not only in the prompt: told to ask before deleting, a voice session was
asked to delete a file and deleted it in the same turn (2026-10-24, the first live test of
the prompt-only rule). Additive work runs freely (a new file, an append with >>, reads);
changing or removing existing content and outward-facing tool calls are blocked unless the
user's message this turn was a yes. Subagents (Agent, Task) are blocked always: no yes unlocks
them. The Bash rules are best effort (see DESTRUCTIVE_BASH).

How "yes" is known: the bridge writes <confirm_dir>/<session_id> at the start of a turn
whose words are a yes (bridge.is_affirmative) and removes it at the start of any other turn,
so a gated action can only run in the turn right after the yes. Exit code 2 blocks the tool
and feeds stderr back to the model, which then asks.

Loaded only into the bridge's own sessions (through --settings), never into interactive
ones. Enable with WAKELARK_CONFIRM_GATE=on in .env. To change the rules, copy this file,
edit DESTRUCTIVE_BASH and GATED_MCP, and set WAKELARK_CONFIRM_GATE_HOOK to your copy.

Usage (the bridge builds this command): confirm_gate.py --confirm-dir DIR
"""
import json
import re
import sys
from pathlib import Path

'''
Bash commands that change or remove existing content. `>>` (append) is allowed; a single
`>` (or `2>`, `&>`, `>|`) onto anything but /dev/null is an overwrite and is gated.
BEST EFFORT: these are the common forms, matched by pattern. A script that does its own
deleting, or a form nobody listed, gets through; the permission settings in the working
folder are the real boundary. cp is gated unless it has -n, tee unless it has -a, so
"copy this photo to the pictures folder" stays free only as `cp -n`.
'''
_NOT_IN_PIPE = r"[^|;&\n]*"
DESTRUCTIVE_BASH = re.compile(
    r"\b(?:rm|rmdir|mv|shred|truncate|unlink|dd|chmod|chown|rsync|sponge)\b"
    r"|\bsed\b" + _NOT_IN_PIPE + r"\s-i"
    r"|\bperl\b" + _NOT_IN_PIPE + r"\s-[a-z]*i"
    r"|\bawk\b" + _NOT_IN_PIPE + r"-i\s*inplace"
    r"|(?<![>&0-9=-])>(?![>&=])\s*(?!/dev/null)[^\s|;&]"          # > file
    r"|(?:^|\s)[0-9]>(?![>&])\s*(?!/dev/null)[^\s|;&]"            # 2> file
    r"|&>(?!>)\s*(?!/dev/null)[^\s|;&]"                           # &> file
    r"|>\|\s*\S"                                                  # >| file
    r"|\bcp\b(?!" + _NOT_IN_PIPE + r"(?:\s-[a-zA-Z]*n|\s--no-clobber))"
    r"|\btee\b(?!" + _NOT_IN_PIPE + r"(?:\s-[a-zA-Z]*a|\s--append))"
    r"|\bfind\b" + _NOT_IN_PIPE + r"\s-delete\b"
    r"|\bln\b" + _NOT_IN_PIPE + r"\s(?:-[a-zA-Z]*f|--force)"
    r"|(?:^|[;&|(]\s*)(?:sudo\s+)?install\b"
    r"|\b(?:pip3?|npm|apt(?:-get)?|brew|cargo|gem)\s+(?:install|uninstall|remove)\b"
    r"|\bpython[0-9.]*\b" + _NOT_IN_PIPE + r"\s-c\b[^\n]*(?:\.remove\(|unlink|rmtree|\.rename\(|\bos\.replace\(|\.move\(|\bshutil\.|\.truncate|\.chmod|\.write\(|\.write_text|\.write_bytes|\bopen\s*\([^,)]*,\s*(?:mode\s*=\s*)?[\'\"][^\'\"]*[wax+])"
    r"|\bgit\s+(?:push|reset|checkout|clean|rm|restore|rebase|commit)\b"
    r"|\b(?:crontab|systemctl|rclone|curl\s+[^|;&]*-X\s*(?:POST|PUT|DELETE|PATCH))\b"
)
'''
Read-only work never asks (2026-11-05: weather and "read the phone state" asked to confirm three times,
because `python3 -c "...open(path)..."` counted as a write, and a scratch file under temp/ counted as
changing content). Reads, lookups and writes to the scratch folders (temp/ in the workspace, /tmp) are
free; only a path that climbs out with `..` is not scratch. rm and mv stay gated everywhere.
'''
_SCRATCH = (r"[\"\']?(?:\./)?(?:temp/|/tmp/)"
            r"(?![^\s|;&]*\.\.)[^\s|;&\"\']*[\"\']?")
_SCRATCH_WRITES = re.compile(
    r"(?:&|[0-9])?>>?\s*" + _SCRATCH
    + r"|\btee\b(?:\s+-[a-zA-Z]+)*\s+" + _SCRATCH
    + r"|\bcp\b(?:\s+-[a-zA-Z]+)*\s+[^|;&\n]*?\s" + _SCRATCH + r"(?=\s*(?:[|;&]|$))")


def _without_scratch_writes(cmd: str) -> str:
    return _SCRATCH_WRITES.sub(" ", cmd)

ALWAYS_BLOCKED = ("Agent", "Task")
SUBAGENT_MESSAGE = ("VOICE CONFIRMATION GATE: voice sessions do not start subagents; they would run where the "
                    "user cannot see or stop them. Describe the work in a sentence and ask how they want it done.")
GATED_MCP = re.compile(r"(?:send|reply|forward|trash|delete|remove|update|create|respond|share|label|spam|post|write)", re.I)


def needs_confirm(tool: str, inp: dict, cwd: Path) -> str | None:
    """A short description of the gated action, or None if it may run without a yes."""
    if tool in ("Edit", "MultiEdit", "NotebookEdit"):
        return f"edit {inp.get('file_path') or inp.get('notebook_path')}"
    if tool == "Write":
        path = Path(str(inp.get("file_path", "")))
        if not path.is_absolute():
            path = cwd / path
        return f"overwrite {path}" if path.exists() else None
    if tool == "Bash":
        cmd = str(inp.get("command", ""))
        return f"run `{cmd[:120]}`" if DESTRUCTIVE_BASH.search(_without_scratch_writes(cmd)) else None
    if tool.startswith("mcp__") and GATED_MCP.search(tool.split("__")[-1]):
        return f"call {tool}"
    return None


def main(argv: list[str]) -> int:
    if len(argv) != 3 or argv[1] != "--confirm-dir":
        print("usage: confirm_gate.py --confirm-dir DIR", file=sys.stderr)
        return 1
    confirm_dir = Path(argv[2])
    try:
        ev = json.load(sys.stdin)
    except json.JSONDecodeError:
        return 0  # not a hook event; never block on our own parse failure
    if str(ev.get("tool_name") or "") in ALWAYS_BLOCKED:
        print(SUBAGENT_MESSAGE, file=sys.stderr)  # no yes unlocks this one
        return 2
    sid = re.sub(r"[^A-Za-z0-9_-]", "", str(ev.get("session_id") or ""))
    what = needs_confirm(str(ev.get("tool_name") or ""), ev.get("tool_input") or {}, Path(ev.get("cwd") or "."))
    if what is None:
        return 0
    if sid and (confirm_dir / sid).exists():
        return 0
    print(f"VOICE CONFIRMATION GATE: blocked, you tried to {what} without the user's spoken yes. "
          "Say in one or two sentences what you will change, then stop and wait. "
          "It can run in the turn after they say yes.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
