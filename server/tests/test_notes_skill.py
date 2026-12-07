"""
Write mode, the undo window and the takeanote skill's script (claude/skills/takeanote/filenote.py).
The script and the bridge share one record format; the round trip test is the contract.
"""
import importlib.util
import json
import time
from datetime import datetime

import pytest

from conftest import SID, SERVER_DIR, reconfigure, sse_events
from wakelark_bridge import config, setup_cmd, writemode

SKILL_DIR = SERVER_DIR.parent / "claude" / "skills" / "takeanote"
spec = importlib.util.spec_from_file_location("filenote", SKILL_DIR / "filenote.py")
filenote = importlib.util.module_from_spec(spec)
spec.loader.exec_module(filenote)
NOW = datetime(2026, 10, 29, 14, 5)


@pytest.mark.parametrize("header,expected,tag", [
    (None, ("confirm", 0), "[write-mode] confirm"), ("", ("confirm", 0), "[write-mode] confirm"),
    ("confirm", ("confirm", 0), "[write-mode] confirm"), ("CONFIRM", ("confirm", 0), "[write-mode] confirm"),
    ("undo:5", ("undo", 5), "[write-mode] undo 10"), ("undo:0", ("undo", 1), "[write-mode] undo 8"),
    ("undo:999", ("undo", 30), "[write-mode] undo 30"),
    ("undo:", ("confirm", 0), "[write-mode] confirm"), ("undo:5; rm -rf", ("confirm", 0), "[write-mode] confirm"),
    ("write", ("confirm", 0), "[write-mode] confirm"), ("undo:-3", ("confirm", 0), "[write-mode] confirm"),
])
def test_write_mode_header(header, expected, tag):
    '''An unreadable header means confirm, and a header can only ever put one of two fixed lines in a turn.'''
    assert writemode.parse(header) == expected and writemode.tag(header) == tag


@pytest.mark.parametrize("said,yes", [
    ("cancel", True), ("Cancel.", True), ("cancel that", True), ("undo", True), ("undo that", True), ("never mind", True),
    ("nevermind", True), ("scratch that", True), ("okay cancel", True), ("take it back", True),
    ("cancel the meeting with Sam on Friday", False), ("don't cancel", False), ("undo the changes in the config file please now", False),
    ("what is a cancel window", False), ("", False),
])
def test_undo_phrases(said, yes):
    assert writemode.is_undo_request(said) is yes


def notes_env(tmp_path, style="daily"):
    return {"WAKELARK_NOTES_DIR": str(tmp_path / "notes"), "WAKELARK_NOTES_STYLE": style,
            "WAKELARK_UNDO_FILE": str(tmp_path / "undo.json")}


def run(env, *argv, now=NOW):
    return filenote.main(list(argv), env=env, now=now)


def test_daily_note_task_and_sections(tmp_path, capsys):
    env = notes_env(tmp_path)
    assert run(env, "add", "--text", "  - buy milk  ") == 0
    assert "Filed in today's notes." in capsys.readouterr().out
    run(env, "add", "--kind", "task", "--text", "renew the permit")
    run(env, "add", "--text", "call plumber about the sink", now=datetime(2026, 10, 29, 15, 30))
    text = (tmp_path / "notes" / "2026-10-29.md").read_text()
    assert text == "## Notes\n- 14:05 buy milk\n- 15:30 call plumber about the sink\n\n## Tasks\n- [ ] renew the permit\n"


def test_topic_style_and_safe_names(tmp_path, capsys):
    env = notes_env(tmp_path, "topic")
    run(env, "add", "--text", "tomatoes need staking", "--topic", "Garden")
    run(env, "add", "--text", "x", "--topic", "../../etc")
    run(env, "add", "--text", "no topic given")
    capsys.readouterr()
    assert (tmp_path / "notes" / "garden" / "notes.md").read_text() == "- 2026-10-29 14:05 tomatoes need staking\n"
    assert (tmp_path / "notes" / "etc" / "notes.md").exists() and (tmp_path / "notes" / "inbox" / "notes.md").exists()
    assert not (tmp_path / "etc").exists()
    run(env, "topics")
    assert capsys.readouterr().out.split() == ["etc", "garden", "inbox"]
    run(env, "add", "--kind", "task", "--text", "tasks stay in the daily note", "--topic", "garden")
    assert "## Tasks" in (tmp_path / "notes" / "2026-10-29.md").read_text()


def test_unconfigured_and_empty_text_fail_loudly(tmp_path, capsys):
    assert run({}, "add", "--text", "x") == 2 and "WAKELARK_NOTES_DIR is not set" in capsys.readouterr().err
    assert run(notes_env(tmp_path), "add", "--text", " - ") == 2


def test_it_never_writes_outside_the_notes_folder(tmp_path):
    with pytest.raises(SystemExit):
        filenote.apply(tmp_path / "elsewhere.md", None, "- x", tmp_path / "notes")


def test_dry_run_writes_nothing(tmp_path, capsys):
    run(notes_env(tmp_path), "add", "--text", "x", "--dry-run")
    assert "Would file" in capsys.readouterr().out and not (tmp_path / "notes").exists()


def test_undo_round_trip_new_file_and_appended_file(tmp_path, capsys):
    env = notes_env(tmp_path)
    undo, root = tmp_path / "undo.json", tmp_path / "notes"
    run(env, "add", "--text", "first", "--window", "5")
    assert "Undo window 5 seconds." in capsys.readouterr().out
    f = root / "2026-10-29.md"
    rec = json.loads(undo.read_text())
    now = rec["ts"]
    assert writemode.undo_last(undo, root, now=now + 2) == "Undone." and not f.exists() and not undo.exists()
    run(env, "add", "--text", "keep me")
    run(env, "add", "--text", "second", "--window", "5")
    before = f.read_text()
    assert "second" in before
    assert writemode.undo_last(undo, root, now=json.loads(undo.read_text())["ts"] + 1) == "Undone."
    assert f.read_text() == "## Notes\n- 14:05 keep me\n"


def test_undo_refuses_when_late_changed_elsewhere_or_unrecorded(tmp_path):
    env = notes_env(tmp_path)
    undo, root = tmp_path / "undo.json", tmp_path / "notes"
    f = root / "2026-10-29.md"
    run(env, "add", "--text", "one", "--window", "5")
    ts = json.loads(undo.read_text())["ts"]
    late = ts + writemode.effective_window(5) + 1
    assert writemode.live_record(undo, now=late) is None                          # window (and grace) closed
    assert writemode.undo_last(undo, root, now=late) is None and undo.exists()    # and nothing consumed
    f.write_text(f.read_text() + "- edited by hand\n")
    assert "changed since" in writemode.undo_last(undo, root, now=ts + 1) and "edited by hand" in f.read_text()
    assert not undo.exists()
    assert writemode.undo_last(undo, root) is None                                # a second cancel finds nothing
    run(env, "add", "--text", "no window")                                        # window 0 records nothing
    assert not undo.exists()
    undo.write_text(json.dumps({"path": "/etc/passwd", "ts": 1e12, "window": 5, "existed": True, "before": "", "after_sha": "x"}))
    assert writemode.undo_last(undo, root, now=1e12) == "I could not undo that."  # outside the notes folder
    undo.write_text("{broken")
    assert writemode.live_record(undo) is None


def test_effective_window_has_a_grace_and_an_eight_second_floor():
    assert writemode.effective_window(5) == 5 + writemode.UNDO_GRACE_S
    assert writemode.effective_window(1) >= 8 and writemode.effective_window(3) >= 8
    assert writemode.effective_window(30) == 30 + writemode.UNDO_GRACE_S


def test_restamp_starts_the_window_when_the_reply_is_done(tmp_path):
    undo = tmp_path / "undo.json"
    rec = {"path": str(tmp_path / "n.md"), "existed": False, "before": None, "after_sha": "x", "ts": 100.0, "window": 10}   # the record's window is the spoken one (v54)
    undo.write_text(json.dumps(rec))
    assert writemode.live_record(undo, now=100 + 11) is None                       # written long before the reply ended
    assert writemode.restamp(undo, since=90.0, now=108.0)
    assert json.loads(undo.read_text())["ts"] == 108.0
    assert writemode.live_record(undo, now=108 + 10) is not None                    # 10 s after the reply: still open
    assert writemode.live_record(undo, now=108 + 11) is None
    assert not writemode.restamp(undo, since=200.0, now=300.0)                     # a record from an earlier turn is left alone
    assert json.loads(undo.read_text())["ts"] == 108.0
    assert not writemode.restamp(tmp_path / "missing.json", since=0)
    undo.write_text("{broken")
    assert not writemode.restamp(undo, since=0)


def test_undo_is_off_without_a_notes_folder(tmp_path):
    undo, f = tmp_path / "undo.json", tmp_path / "n.md"
    f.write_text("new\n")
    undo.write_text(json.dumps({"path": str(f), "existed": True, "before": "old\n", "ts": 100.0, "window": 5,
                                "after_sha": writemode._sha("new\n")}))
    assert writemode.undo_last(undo, None, now=101.0) == "Undo is off because no notes folder is set."
    assert f.read_text() == "new\n"                                                 # nothing was written


def test_undo_never_writes_outside_the_notes_folder(tmp_path):
    root, outside = tmp_path / "notes", tmp_path / "other.md"
    root.mkdir()
    outside.write_text("new\n")
    undo = tmp_path / "undo.json"
    undo.write_text(json.dumps({"path": str(outside), "existed": True, "before": "old\n", "ts": 100.0, "window": 5,
                                "after_sha": writemode._sha("new\n")}))
    assert writemode.undo_last(undo, root, now=101.0) == "I could not undo that." and outside.read_text() == "new\n"
    link = root / "link.md"
    link.symlink_to(outside)                                                         # a symlink out of the folder is outside too
    undo.write_text(json.dumps({"path": str(link), "existed": True, "before": "old\n", "ts": 100.0, "window": 5,
                                "after_sha": writemode._sha("new\n")}))
    assert writemode.undo_last(undo, root, now=101.0) == "I could not undo that." and outside.read_text() == "new\n"


def test_bridge_says_undo_is_off_when_no_notes_folder_is_set(br, server, stub_turns, known_session, tmp_path):
    f = tmp_path / "n.md"
    f.write_text("new\n")
    reconfigure(br, notes_dir=None)
    (br.CFG.log_dir / "undo.json").write_text(json.dumps({"path": str(f), "existed": True, "before": "old\n", "ts": time.time(),
                                                          "window": 5, "after_sha": writemode._sha("new\n")}))
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "undo that", "previous_response_id": SID})
    assert "Undo is off" in raw.decode() and f.read_text() == "new\n" and not stub_turns


def test_bridge_restamps_the_undo_record_when_the_turn_ends(br, server, stub_turns, known_session, tmp_path):
    notes = tmp_path / "notes"
    reconfigure(br, notes_dir=notes)
    env = {"WAKELARK_NOTES_DIR": str(notes), "WAKELARK_UNDO_FILE": str(br.CFG.log_dir / "undo.json")}
    stamps = {}
    inner = stub_turns.stub

    def slow_turn(self, text, emit, images=None):
        filenote.main(["add", "--text", "buy milk", "--window", "5"], env=env, now=NOW)       # the skill writes mid-turn
        stamps["written"] = json.loads((br.CFG.log_dir / "undo.json").read_text())["ts"]
        time.sleep(0.3)                                                                  # the model is still talking
        return inner(self, text, emit, images)
    br.Session.run_turn = slow_turn
    server.request("POST", "/v1/responses", {"input": "note that milk", "previous_response_id": SID})
    assert json.loads((br.CFG.log_dir / "undo.json").read_text())["ts"] >= stamps["written"] + 0.25


def test_bridge_answers_cancel_without_a_model_turn(br, server, stub_turns, known_session, tmp_path):
    notes = tmp_path / "notes"
    reconfigure(br, notes_dir=notes)
    env = {"WAKELARK_NOTES_DIR": str(notes), "WAKELARK_UNDO_FILE": str(br.CFG.log_dir / "undo.json")}
    assert br.CFG.child_env()["WAKELARK_UNDO_FILE"] == env["WAKELARK_UNDO_FILE"]
    filenote.main(["add", "--text", "buy milk", "--window", "30"], env=env, now=NOW)
    f = notes / "2026-10-29.md"
    assert f.exists()
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "undo", "previous_response_id": SID})
    assert [e for e, _ in sse_events(raw)][-1] == "response.completed" and "Undone." in raw.decode()
    assert not f.exists() and not stub_turns
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "undo that", "previous_response_id": SID})
    assert stub_turns and "undo that" in stub_turns[0]["text"]                     # nothing to undo: an ordinary turn


def test_write_mode_header_reaches_the_turn(br, server, stub_turns, known_session):
    server.request("POST", "/v1/responses", {"input": "take a note buy milk", "previous_response_id": SID}, {"x-write-mode": "undo:5"})
    server.request("POST", "/v1/responses", {"input": "take a note buy milk", "previous_response_id": SID})
    assert stub_turns[0]["text"].rstrip().endswith("[write-mode] undo 10") and "[write-mode]" not in stub_turns[1]["text"]


def test_config_keys_and_child_env(tmp_path):
    cfg = config.from_env(config.parse_env("WAKELARK_SKILLS_BY_VOICE=off\nWAKELARK_SKILL_DIRS=a:b\n"), tmp_path)
    assert cfg.skills_by_voice is False and cfg.skill_dirs == [tmp_path / "a", tmp_path / "b"]
    d = config.from_env({}, tmp_path)
    assert d.skills_by_voice is True and d.skill_dirs == []
    with pytest.raises(config.ConfigError):
        config.from_env({"WAKELARK_SKILLS_BY_VOICE": "maybe"}, tmp_path)


def test_setup_installs_the_skill_once_and_never_overwrites(tmp_path, capsys):
    from test_setup import _args
    work, other = tmp_path / "work", tmp_path / "w2"
    work.mkdir()
    other.mkdir()
    base = _args(tmp_path, "--no-unit", "--force", "--notes-dir", str(tmp_path), "--workdir", str(work))  # the last --workdir wins
    assert setup_cmd.main(base) == 0
    dest = work / ".claude" / "skills" / "takeanote"
    assert (dest / "SKILL.md").is_file() and (dest / "filenote.py").is_file()
    (dest / "SKILL.md").write_text("my edited copy")
    assert setup_cmd.main(base) == 0
    assert (dest / "SKILL.md").read_text() == "my edited copy" and "already at" in capsys.readouterr().out
    assert setup_cmd.main(base + ["--workdir", str(other), "--no-install-skills"]) == 0 and not (other / ".claude").exists()
    no_notes = _args(tmp_path, "--no-unit", "--force", "--workdir", str(other))
    assert setup_cmd.main(no_notes) == 0 and not (other / ".claude").exists()                   # no notes folder: no skill
    assert setup_cmd.main(no_notes + ["--install-skills"]) == 0 and (other / ".claude" / "skills" / "takeanote").is_dir()


def test_skill_file_is_well_formed():
    text = (SKILL_DIR / "SKILL.md").read_text()
    assert text.startswith("---\nname: takeanote\n") and "\u2014" not in text
    for needle in ("WAKELARK_NOTES_DIR", "[write-mode]", "[[do: remind me at 5 pm to call Sam]]", "Say undo within", "File this under", "[Reminders via the server"):
        assert needle in text
    assert "Say cancel" not in text


def test_the_spoken_undo_window_is_the_real_one(tmp_path):
    # v54: the tag number includes the floor and grace, and the record is kept for exactly that long.
    n = int(writemode.tag("undo:5").rsplit(" ", 1)[1])
    assert n == writemode.spoken_window(5) == 10
    assert writemode.spoken_window(1) == 8 and writemode.spoken_window(30) == 30
    undo = tmp_path / "undo.json"
    undo.write_text(json.dumps({"path": str(tmp_path / "n.md"), "ts": 100.0, "window": n}))
    assert writemode.live_record(undo, now=100.0 + n) is not None
    assert writemode.live_record(undo, now=100.0 + n + 0.5) is None
