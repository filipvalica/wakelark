"""
The confirm gate (confirm_gate.py): which tool calls need a yes, read-only and scratch forms that pass, and the hook as a subprocess.
"""
import json
import subprocess
import sys

import pytest

from wakelark_bridge import confirm_gate


# ---------------------------------------------------------------- the confirm gate hook

def _hook(event, confirm_dir):
    return subprocess.run([sys.executable, confirm_gate.__file__, "--confirm-dir", str(confirm_dir)],
                          input=json.dumps(event), capture_output=True, text=True, timeout=30)


def test_confirm_gate_rules(tmp_path):
    existing = tmp_path / "exists.md"
    existing.write_text("x")
    for tool, inp in (("Write", {"file_path": "new-note.md"}), ("Bash", {"command": "echo note >> notes.md"}),
                      ("Bash", {"command": "ls docs 2>/dev/null | wc -l > /dev/null"}), ("Read", {"file_path": "/etc/hosts"}),
                      ("mcp__mail__search_threads", {}), ("Bash", {"command": "cat removed-items.txt"}),
                      ("Bash", {"command": "cp -n photo.jpg pictures/"}), ("Bash", {"command": "cp -rn a b"}),
                      ("Bash", {"command": "echo note | tee -a notes.md"}), ("Bash", {"command": "ls 2>&1 | head"}),
                      ("Bash", {"command": "echo x &>> log.txt"}), ("Bash", {"command": "ln -s a b"}),
                      ("Bash", {"command": "find . -name '*.md'"}), ("Bash", {"command": "cat install-notes.md"}),
                      ("Bash", {"command": "python3 notes.py today"})):
        assert confirm_gate.needs_confirm(tool, inp, tmp_path) is None, (tool, inp)
    for tool, inp in (("Write", {"file_path": "exists.md"}), ("Edit", {"file_path": str(existing)}), ("Bash", {"command": "rm notes.md"}), ("Bash", {"command": "mv a b"}),
                      ("Bash", {"command": "sed -i 's/a/b/' f"}), ("Bash", {"command": "echo x > f.md"}),
                      ("Bash", {"command": "git push"}), ("mcp__mail__send_message", {})):
        assert confirm_gate.needs_confirm(tool, inp, tmp_path), (tool, inp)


@pytest.mark.parametrize("cmd", [
    # forms the first version let through (review 2026-10-29): each overwrites or removes with no rm/mv/>.
    "cp a.md notes.md", "cp -r a b", "echo x | tee notes.md", "echo x &> f.txt", "echo x 2> err.txt", "echo x >| f.txt",
    "find . -name '*.tmp' -delete", "ln -sf a b", "ln --force a b", "install a b", "sudo install -m 755 a /usr/bin/b",
    "python3 -c 'import os; os.remove(\"f\")'", "python -c \"import shutil; shutil.rmtree('d')\"",
    "rsync -a --delete a/ b/", "pip install somepackage", "cp a b; cp -n c d"])
def test_confirm_gate_catches_the_more_destructive_shell_forms(tmp_path, cmd):
    assert confirm_gate.needs_confirm("Bash", {"command": cmd}, tmp_path), cmd


def test_subagents_are_blocked_even_after_a_yes(tmp_path):
    (tmp_path / "confirm").mkdir()
    (tmp_path / "confirm" / "abc-1").write_text("yes")
    for tool in ("Agent", "Task"):
        ev = {"session_id": "abc-1", "tool_name": tool, "tool_input": {"prompt": "go"}, "cwd": str(tmp_path)}
        r = _hook(ev, tmp_path / "confirm")
        assert r.returncode == 2 and "do not start subagents" in r.stderr, tool
    # The same flag still unlocks an ordinary gated action: only subagents are unconditional.
    ev = {"session_id": "abc-1", "tool_name": "Bash", "tool_input": {"command": "rm x"}, "cwd": str(tmp_path)}
    assert _hook(ev, tmp_path / "confirm").returncode == 0


def test_confirm_gate_hook_blocks_without_the_flag_and_allows_with_it(tmp_path):
    ev = {"session_id": "abc-1", "tool_name": "Bash", "tool_input": {"command": "rm x"}, "cwd": str(tmp_path)}
    r = _hook(ev, tmp_path / "confirm")
    assert r.returncode == 2 and "VOICE CONFIRMATION GATE" in r.stderr
    (tmp_path / "confirm").mkdir()
    (tmp_path / "confirm" / "abc-1").write_text("yes")
    assert _hook(ev, tmp_path / "confirm").returncode == 0
    assert _hook({**ev, "session_id": "../confirm/abc-1x"}, tmp_path / "confirm").returncode == 2
    assert _hook({**ev, "tool_input": {"command": "ls"}}, tmp_path / "nowhere").returncode == 0



READ_ONLY_FORMS = [
    # 2026-11-05 14:08 and 14:32: both asked to confirm a read; python -c with open() read, then scratch writes.
    "python3 -c \"import json;d=json.load(open('logs/voice-bridge/phone-state.json'));print(d.get('app'))\"",
    "python3 -c \"import json;d=json.load(open('/tmp/sd.json'));print(d['properties']['forecast'])\" 2>&1 | tail -n 1",
    "curl -s -m 20 -o /tmp/sd.json -w '%{http_code}' https://api.weather.gov/points/1,2",
    "mkdir -p temp/wf53 && curl -s -m 20 -o temp/wf53/sd-points.json https://example.com/x",
    "curl -s https://example.com/x > temp/wx.json", "curl -s https://example.com/x 2> temp/err.txt | head",
    "echo hi | tee temp/scratch/out.txt", "cp phone-state.json temp/state-copy.json", "cp -r logs/a /tmp/a-copy",
    "python3 scripts/voice/weather.py --request 'weather in 77043' > /tmp/wx.txt",
    "python3 -c \"print('a b'.replace('a','c'))\"",
]
STILL_GATED_FORMS = [
    "echo x > temp/../Vault/a.md", "echo x > Vault/a.md", "cp temp/a.md Vault/a.md", "echo x | tee Vault/a.md",
    "rm temp/voice-probe.txt", "mv temp/a temp/b",
    "python3 -c \"open('f.txt','w').write('x')\"", "python3 -c \"import os; os.replace('a','b')\"",
    "python3 -c \"from pathlib import Path; Path('f').write_text('x')\"",
    "python3 -c \"open('temp/x.txt','a').write('x')\"",
]


@pytest.mark.parametrize("cmd", READ_ONLY_FORMS)
def test_gate_lets_read_only_work_and_scratch_writes_through(tmp_path, cmd):
    assert confirm_gate.needs_confirm("Bash", {"command": cmd}, tmp_path) is None, cmd


@pytest.mark.parametrize("cmd", STILL_GATED_FORMS)
def test_gate_still_stops_real_changes_next_to_scratch(tmp_path, cmd):
    assert confirm_gate.needs_confirm("Bash", {"command": cmd}, tmp_path), cmd
