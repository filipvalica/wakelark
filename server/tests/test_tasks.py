"""
Tasks plug-in: the command and file sources, the endpoints, the rig fixture rule (x-test-run never reaches the real
source), config validation, and the voice CLI's stage-then-confirm write.
"""
import json
import os
import stat
from pathlib import Path
import sys

import pytest

from conftest import reconfigure
from wakelark_bridge import config, tasks

OTHER = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
ROW = {"id": "t1", "title": "Renew passport", "status": "open", "due": "2026-12-01", "priority": "high",
       "waiting_on_you": True, "decision": "Expedite? Default yes.", "updated": "2026-11-18T09:00:00"}


FIXTURE = Path(__file__).with_name("tasks-fixture.json")  # a copy of the rig's seed, so the tests run without the rig folder


def adapter(tmp_path, rows=(ROW,), fail=None):
    '''A fake adapter script; it logs every call (verb, id, stdin) to calls.log so a test can see what ran.'''
    p = tmp_path / "adapter.py"
    p.write_text(f"""#!{sys.executable}
import sys, json
a = sys.argv[1:]
open({str(tmp_path / 'calls.log')!r}, "a").write(json.dumps([a, sys.stdin.read() if a[0] == "note" else ""]) + "\\n")
if {fail!r} and a[0] != "list":
    sys.stderr.write({fail!r}); sys.exit(3)
print(json.dumps({{"tasks": {list(rows)!r}}}))
""")
    p.chmod(p.stat().st_mode | stat.S_IEXEC)
    return p


def calls(tmp_path):
    f = tmp_path / "calls.log"
    return [json.loads(x) for x in f.read_text().splitlines()] if f.exists() else []


def test_command_source_lists_notes_and_done(tmp_path):
    src = tasks.Source("command", str(adapter(tmp_path)))
    assert src.list()[0]["title"] == "Renew passport"
    src.note("t1", "Go expedited")
    src.done("t1")
    assert calls(tmp_path)[1:] == [[["note", "t1"], "Go expedited"], [["done", "t1"], ""]]


def test_refusal_passes_stderr_back(tmp_path):
    src = tasks.Source("command", str(adapter(tmp_path, fail="task is locked")))
    with pytest.raises(tasks.TaskError, match="task is locked"):
        src.done("t1")


def test_bad_output_missing_binary_and_timeout_are_errors(tmp_path, monkeypatch):
    bad = tmp_path / "bad.sh"
    bad.write_text("#!/bin/sh\necho nope\n")
    bad.chmod(0o755)
    with pytest.raises(tasks.TaskError, match="JSON"):
        tasks.Source("command", str(bad)).list()
    with pytest.raises(tasks.TaskError, match="cannot run"):
        tasks.Source("command", str(tmp_path / "missing")).list()
    monkeypatch.setattr(tasks, "LIST_TIMEOUT_S", 1)
    slow = tmp_path / "slow.sh"
    slow.write_text("#!/bin/sh\nsleep 5\n")
    slow.chmod(0o755)
    with pytest.raises(tasks.TaskError, match="did not answer"):
        tasks.Source("command", str(slow)).list()


def test_ids_that_look_like_options_are_refused(tmp_path):
    with pytest.raises(tasks.TaskError):
        tasks.Source("command", str(adapter(tmp_path))).done("--help")
    assert calls(tmp_path) == []


def test_file_source_round_trip_and_finished_tasks_hidden(tmp_path):
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": [ROW, {**ROW, "id": "t2", "status": "done"}]}))
    src = tasks.Source("file", f)
    assert [t["id"] for t in src.list()] == ["t1"]
    src.note("t1", "Go expedited")
    assert json.loads(f.read_text())["tasks"][0]["notes"][0]["text"] == "Go expedited"
    src.done("t1")
    assert src.list() == []
    with pytest.raises(tasks.TaskError, match="no such task"):
        src.done("zzz")


def test_sorts():
    a = {**tasks.clean(ROW), "id": "a", "due": "2026-12-05", "priority": "low", "waiting_on_you": False, "updated": "2026-11-01"}
    b = {**tasks.clean(ROW), "id": "b", "due": None, "priority": "high", "waiting_on_you": True, "updated": "2026-11-09"}
    c = {**tasks.clean(ROW), "id": "c", "due": "2026-12-01", "priority": None, "waiting_on_you": False, "updated": "2026-11-05"}
    ids = lambda by: [t["id"] for t in tasks.sort_tasks([a, b, c], by)]
    assert ids("due") == ["c", "a", "b"] and ids("priority") == ["b", "a", "c"]
    assert ids("waiting")[0] == "b" and ids("updated") == ["b", "c", "a"]


def test_config_exactly_one_source_and_keys(tmp_path):
    with pytest.raises(config.ConfigError, match="only one"):
        config.from_env({"WAKELARK_TASKS_COMMAND": "x", "WAKELARK_TASKS_FILE": "f.json"}, tmp_path)
    cfg = config.from_env({"WAKELARK_TASKS_COMMAND": "python3 a.py --x"}, tmp_path)
    assert cfg.tasks_enabled and not config.from_env({}, tmp_path).tasks_enabled


def test_http_disabled_then_command_and_refusal(br, server, tmp_path):
    assert server.request("GET", "/v1/tasks")[0] == 200
    _, raw, _ = server.request("GET", "/v1/tasks")
    assert json.loads(raw) == {"enabled": False, "source": None, "tasks": []}
    _, raw, _ = server.request("POST", "/v1/tasks/t1/done", {})
    assert json.loads(raw)["ok"] is False
    reconfigure(br, tasks_command=str(adapter(tmp_path, fail="locked by an agent")))
    out = json.loads(server.request("GET", "/v1/tasks")[1])
    assert out["enabled"] and out["source"] == "command" and out["tasks"][0]["id"] == "t1"
    out = json.loads(server.request("POST", "/v1/tasks/t1/note", {"text": "yes"})[1])
    assert out == {"ok": False, "error": "locked by an agent"}


def test_rig_request_never_touches_the_real_source(br, server, tmp_path):
    reconfigure(br, tasks_command=str(adapter(tmp_path)), tasks_test_file=FIXTURE)
    hdr = {"x-test-run": "run-9"}
    out = json.loads(server.request("GET", "/v1/tasks", headers=hdr)[1])
    assert out["source"] == "test" and len(out["tasks"]) == 5
    assert json.loads(server.request("POST", "/v1/tasks/fx2/done", {}, hdr)[1])["ok"] is True
    assert json.loads(server.request("POST", "/v1/tasks/t1/done", {}, hdr)[1])["ok"] is False  # real id: not in the fixture
    assert calls(tmp_path) == []  # the adapter was never run for a rig request
    after = json.loads(server.request("GET", "/v1/tasks", headers=hdr)[1])
    assert len(after["tasks"]) == 4
    # a new run id starts again from the seed, and the seed is never written
    fresh = json.loads(server.request("GET", "/v1/tasks", headers={"x-test-run": "run-10"})[1])
    assert len(fresh["tasks"]) == 5
    assert "fx2" in br.CFG.tasks_test_path.read_text() and "done" not in br.CFG.tasks_test_path.read_text().split('"fx2"')[1][:60]


def test_test_source_refuses_done_on_a_refuse_row(br, server, tmp_path):
    reconfigure(br, tasks_command=str(adapter(tmp_path)), tasks_test_file=FIXTURE)
    hdr = {"x-test-run": "run-11"}
    out = json.loads(server.request("POST", "/v1/tasks/fx1/done", {}, hdr)[1])
    assert out["ok"] is False and "refusal" in out["error"]
    assert json.loads(server.request("POST", "/v1/tasks/fx1/note", {"text": "hi"}, hdr)[1])["ok"] is True


def test_auth_applies(br, server):
    reconfigure(br, token="x")
    assert server.request("GET", "/v1/tasks")[0] == 401
    assert server.request("POST", "/v1/tasks/a/done", {})[0] == 401


def test_rig_session_env_gets_fixture_and_real_env_gets_command(br, tmp_path, monkeypatch):
    monkeypatch.setenv("WAKELARK_TASKS_COMMAND", "inherited")
    cfg = config.from_env({"WAKELARK_TASKS_COMMAND": "adapter", "WAKELARK_LOG_DIR": str(tmp_path)}, tmp_path)
    real, rig = cfg.child_env(), cfg.child_env(rig="run-1")
    assert real["WAKELARK_TASKS_COMMAND"] == "adapter" and "WAKELARK_TASKS_FILE" not in real
    assert "WAKELARK_TASKS_COMMAND" not in rig and rig["WAKELARK_TASKS_FILE"].endswith("tasks-test/run-1.json")
    assert "WAKELARK_TASKS_COMMAND" not in config.Config().child_env()


def test_prompt_mentions_tasks_only_when_enabled(br, tmp_path):
    br.PROMPT_TEMPLATE = "x\n{audio_rules}"
    assert "decisions" not in br.voice_prompt().lower()
    reconfigure(br, tasks_file=tmp_path / "t.json")
    assert "Decisions round" in br.voice_prompt() and "tasks.py" in br.voice_prompt()


def run_cli(args, env, capsys, monkeypatch):
    for k in ("WAKELARK_TASKS_COMMAND", "WAKELARK_TASKS_FILE", "WAKELARK_TASKS_STATE", "WAKELARK_TASKS_KIND"):
        monkeypatch.delenv(k, raising=False)
    for k, v in env.items():
        monkeypatch.setenv(k, str(v))
    rc = tasks.main(args)
    cap = capsys.readouterr()
    return rc, cap.out, cap.err


def cli_env(tmp_path, f, name="s1"):
    return {"WAKELARK_TASKS_FILE": f, "WAKELARK_TASKS_STATE": tmp_path / "state" / name}


def user_speaks(env):
    """What the bridge does at the start of each user turn of a session."""
    return tasks.bump_turn(tasks.Path(str(env["WAKELARK_TASKS_STATE"])))


def test_cli_stages_then_confirm_writes(tmp_path, capsys, monkeypatch):
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": [ROW]}))
    env = cli_env(tmp_path, f)
    user_speaks(env)
    rc, out, _ = run_cli(["list", "--waiting"], env, capsys, monkeypatch)
    assert rc == 0 and json.loads(out)["id"] == "t1"
    rc, out, _ = run_cli(["note", "t1", "Go", "expedited"], env, capsys, monkeypatch)
    assert rc == 0 and "STAGED, NOT SAVED" in out and "notes" not in json.loads(f.read_text())["tasks"][0]
    user_speaks(env)
    rc, out, _ = run_cli(["confirm"], env, capsys, monkeypatch)
    assert out.strip() == "saved" and json.loads(f.read_text())["tasks"][0]["notes"][0]["text"] == "Go expedited"
    rc, _, err = run_cli(["confirm"], env, capsys, monkeypatch)
    assert rc == 1 and "nothing is staged" in err


def test_confirm_refused_until_the_user_has_spoken_again(tmp_path, capsys, monkeypatch):
    """The staged write waits for the user's next message: the model cannot stage and confirm inside one turn."""
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": [ROW]}))
    env = cli_env(tmp_path, f)
    user_speaks(env)
    run_cli(["done", "t1"], env, capsys, monkeypatch)
    rc, _, err = run_cli(["confirm"], env, capsys, monkeypatch)
    assert rc == 1 and "not confirmed" in err and json.loads(f.read_text())["tasks"][0]["status"] == "open"
    user_speaks(env)
    assert run_cli(["confirm"], env, capsys, monkeypatch)[0] == 0
    assert json.loads(f.read_text())["tasks"][0]["status"] == "done"


def test_a_staged_write_belongs_to_its_session(tmp_path, capsys, monkeypatch):
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": [ROW]}))
    a, b = cli_env(tmp_path, f, "sa"), cli_env(tmp_path, f, "sb")
    user_speaks(a)
    run_cli(["done", "t1"], a, capsys, monkeypatch)
    user_speaks(a), user_speaks(b), user_speaks(b)
    rc, _, err = run_cli(["confirm"], b, capsys, monkeypatch)
    assert rc == 1 and "nothing is staged" in err


def test_cli_cancel_expiry_and_refusal(tmp_path, capsys, monkeypatch):
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": [ROW]}))
    env = cli_env(tmp_path, f)
    user_speaks(env)
    run_cli(["done", "t1"], env, capsys, monkeypatch)
    run_cli(["cancel"], env, capsys, monkeypatch)
    user_speaks(env)
    assert run_cli(["confirm"], env, capsys, monkeypatch)[0] == 1
    run_cli(["done", "t1"], env, capsys, monkeypatch)
    user_speaks(env)
    monkeypatch.setattr(tasks.time, "time", lambda: 9e12)
    assert "expired" in run_cli(["confirm"], env, capsys, monkeypatch)[2]
    assert json.loads(f.read_text())["tasks"][0]["status"] == "open"
    cmd = adapter(tmp_path, fail="not allowed")
    env = {"WAKELARK_TASKS_COMMAND": cmd, "WAKELARK_TASKS_STATE": tmp_path / "state" / "s2"}
    monkeypatch.undo()
    user_speaks(env)
    run_cli(["done", "t1"], env, capsys, monkeypatch)
    user_speaks(env)
    rc, _, err = run_cli(["confirm"], env, capsys, monkeypatch)
    assert rc == 1 and "not allowed" in err
    assert run_cli(["list"], {}, capsys, monkeypatch)[0] == 2  # no source: not set up


def test_voice_path_of_a_rig_session_honours_refusals(tmp_path, capsys, monkeypatch):
    """The child's source is the test kind, so a task marked refuse is refused on the voice path too."""
    seed = tmp_path / "seed.json"
    seed.write_text(json.dumps({"tasks": [{**ROW, "id": "fx1", "refuse": True}]}))
    cfg = config.from_env({"WAKELARK_TASKS_COMMAND": "real", "WAKELARK_LOG_DIR": str(tmp_path / "logs"),
                           "WAKELARK_TASKS_TEST_FILE": str(seed)}, tmp_path)
    env = cfg.child_env(rig="run-4", session_id="s9")
    assert env["WAKELARK_TASKS_KIND"] == "test" and "WAKELARK_TASKS_COMMAND" not in env
    assert "WAKELARK_TASKS_KIND" not in cfg.child_env(session_id="s9")
    cli = {k: env[k] for k in ("WAKELARK_TASKS_FILE", "WAKELARK_TASKS_STATE", "WAKELARK_TASKS_KIND")}
    cli["WAKELARK_TASKS_KIND"] = env["WAKELARK_TASKS_KIND"]
    monkeypatch.setenv("WAKELARK_TASKS_KIND", "test")
    user_speaks(cli)
    run_cli(["done", "fx1"], cli, capsys, monkeypatch)
    monkeypatch.setenv("WAKELARK_TASKS_KIND", "test")
    user_speaks(cli)
    rc, _, err = run_cli(["confirm"], cli, capsys, monkeypatch)
    assert rc == 1 and "refusal" in err


def test_writes_use_a_unique_temp_name_and_replace(tmp_path, monkeypatch):
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": [ROW]}))
    seen = []
    real = os.replace
    monkeypatch.setattr(tasks.os, "replace", lambda a, b: (seen.append(str(a)), real(a, b))[1])
    tasks.Source("file", f).note("t1", "hi")
    tasks.test_copy(tmp_path / "missing-seed.json", tmp_path / "copies", "r1")
    assert len(seen) == 2 and all(str(os.getpid()) in x and x != f"{f}.tmp" for x in seen)
    assert not list(tmp_path.rglob("*.tmp"))


def test_an_id_with_a_trailing_newline_is_not_an_id(tmp_path):
    with pytest.raises(tasks.TaskError):
        tasks.Source("command", str(adapter(tmp_path))).done("t1\n")
    assert calls(tmp_path) == []


def test_malformed_test_run_never_reaches_the_real_source(br, server, tmp_path):
    reconfigure(br, tasks_command=str(adapter(tmp_path)), tasks_test_file=FIXTURE)
    hdr = {"x-test-run": "bad id;x"}
    out = json.loads(server.request("GET", "/v1/tasks", headers=hdr)[1])
    assert out["error"] == "bad x-test-run" and out["tasks"] == []
    out = json.loads(server.request("POST", "/v1/tasks/t1/done", {}, hdr)[1])
    assert out == {"ok": False, "error": "bad x-test-run"}
    assert calls(tmp_path) == []


def test_a_rig_turn_never_adopts_a_spare_or_a_process_with_the_real_environment(br, monkeypatch):
    killed = []
    monkeypatch.setattr(br.Session, "alive", lambda self: True)
    monkeypatch.setattr(br.Session, "kill", lambda self, reason=None: killed.append(self.id))
    monkeypatch.setattr(br, "RIG_SESSIONS", {})
    spare = br.Session("spare-1", resume=False)
    monkeypatch.setitem(br.SPARE, "sess", spare)
    br._TEST.run = "run-5"
    try:
        sess, rig = br.session_for_turn(None)
        assert rig and sess is not spare and br.SPARE["sess"] is spare and sess.rig == "run-5"
        # a session whose process was started for no run: killed, so the next spawn gets the rig environment
        other = br.Session(OTHER, resume=False)
        other.rig = None
        br.save_sessions({OTHER: {"created": "x", "turns": 0}})
        br.SESSIONS[OTHER] = other
        br.RIG_SESSIONS["run-5"] = OTHER
        sess, _ = br.session_for_turn(OTHER)  # mid-run the phone sends an id; none would mean adb `new`
        assert sess is other and killed[-1:] == [OTHER] and other.rig == "run-5"
    finally:
        br._TEST.run = None
        br.SPARE["sess"] = None


def test_the_bridge_counts_user_turns_for_the_voice_session(br, tmp_path, monkeypatch):
    reconfigure(br, tasks_file=tmp_path / "t.json")
    s = br.Session("sess-7", resume=False)
    monkeypatch.setattr(s, "alive", lambda: True)
    monkeypatch.setattr(s, "_read_turn", lambda proc, content, emit: {})
    s.proc, s.proc_model = object(), br.CFG.model
    monkeypatch.setattr(br, "set_confirm_flag", lambda *a: None)
    s.run_turn("hi", lambda d: None)
    s.run_turn("again", lambda d: None)
    assert (br.CFG.log_dir / "tasks-state" / "sess-7.turn").read_text() == "2"


def test_the_newest_note_comes_back_as_last_note():
    from wakelark_bridge import tasks
    row = tasks.clean({"id": "x1", "title": "Renew passport", "notes": [{"text": "old"}, {"text": "Decision: yes"}]})
    assert row["last_note"] == "Decision: yes"
    assert tasks.clean({"id": "x2", "title": "Book dentist"})["last_note"] is None


def test_list_ends_with_counts_from_code(tmp_path, capsys, monkeypatch):
    """v72 rig 2026-11-21: the model called the tasks after the first three "waiting on you". The counts now come from code."""
    rows = [dict(ROW, id=f"t{i}", title=f"T{i}", waiting_on_you=i in (3, 4)) for i in range(1, 6)]
    f = tmp_path / "t.json"
    f.write_text(json.dumps({"tasks": rows}))
    rc, out, _ = run_cli(["list"], cli_env(tmp_path, f), capsys, monkeypatch)
    lines = out.strip().splitlines()
    assert rc == 0 and len(lines) == 6 and all(json.loads(x)["id"] for x in lines[:5])
    assert lines[-1] == "COUNT: 5 tasks. After the first three, say there are 2 more." and "waiting" not in lines[-1]
    rc, out, _ = run_cli(["list", "--waiting"], cli_env(tmp_path, f), capsys, monkeypatch)
    assert "COUNT" not in out and len(out.strip().splitlines()) == 2
