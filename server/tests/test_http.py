"""
Endpoint routing and auth, the camera look (find, watch, zoom, burst, compare), the real Session against a fake claude binary,
dropped clients, split_say, photo_turn_text, parse_input and the desk test-run id, over real HTTP with a stubbed claude process.
"""
import base64
import json
import subprocess
import sys
from pathlib import Path

import pytest

from conftest import SID, reconfigure, sse_events, take as _take

FRAME = base64.b64encode(b"\xff\xd8 fake jpeg \xff\xd9").decode()
GOOD = {"say": "The left one.", "boxes": [{"label": "pick", "box": [100, 50, 300, 400], "confidence": 0.8}],
        "arrow": None, "request": None, "crop": None, "speak": True}


def _look_body(**kw):
    return {"session_id": SID, "image": FRAME, "width": 1024, "height": 768, "mode": "find",
            "question": "which one is best", "context": "user: garden spray", **kw}


def _fn(*answers):
    calls = []

    def fn(images, prompt, schema, model, timeout):
        calls.append({"images": images, "prompt": prompt, "model": model})
        a = answers[len(calls) - 1]
        if isinstance(a, BaseException):
            raise a
        return a, {"total_cost_usd": 0.01, "usage": {"input_tokens": 3, "output_tokens": 40}}
    fn.calls = calls
    return fn


# ---------------------------------------------------------------- routing

def test_turn_streams_created_delta_completed_and_logs(br, server, stub_turns):
    status, raw, headers = server.request("POST", "/v1/responses", {"input": "hello"}, {"x-app-version": "v40"})
    ev = sse_events(raw)
    assert status == 200 and headers["Content-Type"] == "text/event-stream"
    assert [e for e, _ in ev] == ["response.created", "response.output_text.delta", "response.completed"]
    sid = ev[0][1]["id"]
    assert ev[1][1]["delta"] == "Done." and ev[2][1]["id"] == sid
    t = stub_turns[0]["text"]
    assert t.startswith("[App v40] [") and t.endswith("] hello")
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert rec["session"] == sid and rec["reply"] == "Done." and rec["model"] == "haiku"
    # The id from response.created continues the same session; the app tag is not repeated.
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "again", "previous_response_id": sid},
                                    {"x-app-version": "v40"})
    assert sse_events(raw)[0][1]["id"] == sid and "[App" not in stub_turns[1]["text"]


def test_failed_turn_is_response_failed_not_a_hang(br, server, stub_turns):
    stub_turns.stub.reply = RuntimeError("claude exited mid-turn: boom")
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "hello"})
    ev = sse_events(raw)
    assert status == 200 and ev[-1][0] == "response.failed" and "boom" in ev[-1][1]["response"]["error"]["message"]
    assert json.loads(br.TURNS_LOG.read_text())["error"].startswith("claude exited")


def _reply(raw):
    return "".join(d["delta"] for e, d in sse_events(raw) if e == "response.output_text.delta")


def test_a_retried_turn_is_replayed_not_run_again(br, server, stub_turns):
    # 2026-11-12 12:53: the reply was ready in 2 s but the connection died, so the phone asks again with the same id.
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello"}, {"x-turn-id": "t1"})
    sid = sse_events(raw)[0][1]["id"]
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": sid}, {"x-turn-id": "t1"})
    assert _reply(raw) == "Done." and sse_events(raw)[-1][0] == "response.completed" and len(stub_turns) == 1
    server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": sid}, {"x-turn-id": "t2"})
    assert len(stub_turns) == 2  # a new turn id is a new turn, even with the same words


def test_a_retry_while_the_turn_runs_waits_for_it_instead_of_killing_it(br, server, stub_turns, monkeypatch):
    import threading
    monkeypatch.setattr(br, "KEEPALIVE_S", 0.05)
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hi"})
    sid = sse_events(raw)[0][1]["id"]
    go, started, out = threading.Event(), threading.Event(), {}
    plain = stub_turns.stub

    def slow(self, text, emit, images=None):
        started.set()
        assert go.wait(5)
        return plain(self, text, emit, images)
    monkeypatch.setattr(br.Session, "run_turn", slow)
    monkeypatch.setattr(br.Session, "kill", lambda self, reason=None: pytest.fail("the retry killed the running turn"))
    body = {"input": "hello", "previous_response_id": sid}
    first = threading.Thread(target=lambda: out.update(first=server.request("POST", "/v1/responses", body, {"x-turn-id": "t9"})))
    first.start()
    assert started.wait(5)
    retry = threading.Thread(target=lambda: out.update(retry=server.request("POST", "/v1/responses", body, {"x-turn-id": "t9"})))
    retry.start()
    retry.join(0.3)
    assert retry.is_alive()  # waiting on the running turn, sending heartbeats
    go.set()
    first.join(5), retry.join(5)
    assert _reply(out["retry"][1]) == "Done." and "response.in_progress" in [e for e, _ in sse_events(out["retry"][1])]
    assert len(stub_turns) == 2  # "hi" and one "hello"


def test_leading_logged_claim_is_cut_from_the_stream(br, server, stub_turns):
    stub_turns.stub.reply = "Logged: the shelf is level."
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "check the shelf"})
    assert "".join(d["delta"] for e, d in sse_events(raw) if e == "response.output_text.delta") == "The shelf is level."


def test_bad_requests(br, server):
    assert server.request("POST", "/v1/responses", {"input": ""})[0] == 400
    assert server.request("POST", "/v1/responses", raw="{nope")[0] == 400
    assert server.request("POST", "/v1/nothing", {})[0] == 404
    assert server.request("GET", "/nothing")[0] == 404
    assert server.request("GET", "/apk")[0] == 404           # no apk_path configured
    status, body, _ = server.request("GET", "/health")
    assert status == 200 and json.loads(body) == {"ok": True, "model": "haiku", "live_sessions": 0}


def test_health_reports_a_count_never_session_ids(br, server, stub_turns):
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello"})
    sid = sse_events(raw)[0][1]["id"]
    status, body, _ = server.request("GET", "/health")
    assert status == 200 and json.loads(body)["live_sessions"] == 1 and sid not in body.decode()
    reconfigure(br, token="s3cret-token")
    assert server.request("GET", "/health")[0] == 401                       # and nothing at all without the token


def test_notes_reach_the_model_in_order_but_messages_never_reach_the_log(br, server, stub_turns, known_session):
    br.inbox_append({"kind": "message", "id": "m1", "sender": "Sam", "app": "Messages", "group": None,
                     "text": "running late", "sent_at": 0})
    br.look.queue_camera_note(known_session, "The left one.", [])
    h = {"x-assistant-name": "Max", "x-share-messages": "1", "x-app-timers": "pasta|240"}
    assert server.request("POST", "/v1/responses", {"input": "what did Sam say", "previous_response_id": SID}, h)[0] == 200
    t = stub_turns[0]["text"]
    assert t.index("[name] You are now called Max.") < t.index("[messages]") < t.index("[camera] I looked:") \
        < t.index("what did Sam say") < t.index("[Phone timers, live from the app: pasta, about 4 minutes left]")
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert "running late" not in rec["user"] and rec["inbox_messages"] == 1 and "[camera]" in rec["user"]
    assert br.load_sessions()[SID]["assistant_name"] == "Max" and stub_turns[0]["name"] == "Max"
    # A broken note is context lost, never a lost turn; sharing off keeps stored messages out.
    br.inbox_append({"kind": "message", "id": "m2", "sender": "Sam", "app": "Messages", "text": "here now", "sent_at": 0})
    assert server.request("POST", "/v1/responses", {"input": "and now", "previous_response_id": SID},
                          {**h, "x-share-messages": "0"})[0] == 200
    assert "[messages]" not in stub_turns[1]["text"] and "[name]" not in stub_turns[1]["text"]


def test_asked_messages_reach_the_model_but_are_never_stored(br, server, stub_turns, known_session):
    import time
    msg = {"sender": "Sam", "app": "Messages", "text": "running late, sorry", "sent_at": int((time.time() - 120) * 1000),
           "status": ["announced"]}
    server.request("POST", "/v1/responses", {"input": "what did Sam say", "previous_response_id": SID,
                                             "phone_messages": [msg]}, {"x-share-messages": "0"})
    assert "Sam (Messages): running late, sorry [announced]" in stub_turns[0]["text"]
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert "running late" not in json.dumps(rec) and rec["inbox_asked"] is True
    assert not br.INBOX_LOG.exists() and not br.INBOX_SEEN.exists()


def test_inbox_endpoint_and_clear(br, server):
    ok = server.request("POST", "/v1/inbox", {"kind": "message", "id": "m1", "sender": "Sam", "app": "Messages",
                                              "text": "running late", "sent_at": 0})
    assert ok[0] == 200
    assert server.request("POST", "/v1/inbox", {"kind": "status", "id": "m1", "status": "bogus"})[0] == 400
    assert br.inbox_peek("s")[1] == 1 and not br.INBOX_SEEN.exists()      # a peek marks nothing
    assert _take(br, "s")[1] == 1 and br.INBOX_SEEN.exists()
    status, body, _ = server.request("POST", "/v1/inbox/clear", {})
    assert status == 200 and json.loads(body)["removed"] is True
    assert not br.INBOX_LOG.exists() and not br.INBOX_SEEN.exists()


def test_diag_and_wakeclip_are_filed(br, server):
    assert server.request("POST", "/v1/diag", {"reason": "idle", "lines": ["a", "b"]})[0] == 200
    assert br.PHONE_DIAG_LOG.read_text().endswith("a\nb\n")
    pcm = b"\x00\x01" * 16000
    status, body, _ = server.request("POST", "/v1/wakeclip", raw=pcm, headers={"x-clip-kind": "Wake!", "x-clip-meta": "m"})
    assert status == 200
    idx = json.loads((br.WAKE_CLIP_DIR / "index.jsonl").read_text())
    assert idx["kind"] == "wake" and idx["seconds"] == 1.0 and (br.WAKE_CLIP_DIR / idx["file"]).stat().st_size > 32000
    old = br.WAKE_CLIP_DIR / "2000-01-01"
    old.mkdir()
    server.request("POST", "/v1/wakeclip", raw=pcm)
    assert not old.exists()                               # pruned past wake_clip_days
    assert server.request("POST", "/v1/wakeclip", raw=b"")[0] == 400


def test_apk_serves_a_file_or_the_newest_in_a_folder(br, server, tmp_path):
    d = tmp_path / "apks"
    d.mkdir()
    (d / "app-1.apk").write_bytes(b"one")
    reconfigure(br, apk_path=d)
    status, body, headers = server.request("GET", "/apk")
    assert status == 200 and body == b"one" and 'filename="app-1.apk"' in headers["Content-Disposition"]


# ---------------------------------------------------------------- auth

ENDPOINTS = [("GET", "/health"), ("GET", "/v1/health"), ("POST", "/v1/responses"), ("POST", "/v1/look"),
             ("POST", "/v1/inbox"), ("POST", "/v1/inbox/clear"), ("POST", "/v1/diag"), ("POST", "/v1/wakeclip"),
             ("POST", "/v1/state"), ("POST", "/v1/unknown")]


def test_token_is_required_on_every_endpoint(br, server, stub_turns):
    reconfigure(br, token="s3cret-token")
    for method, path in ENDPOINTS:
        for headers in ({}, {"Authorization": "Bearer wrong"}, {"Authorization": "s3cret-token"},
                        {"Authorization": "Bearer "}):
            status, _, _ = server.request(method, path, {} if method == "POST" else None, headers)
            assert status == 401, (method, path, headers)
    assert stub_turns == [] and not br.TURNS_LOG.exists()
    good = {"Authorization": "Bearer s3cret-token"}
    assert server.request("GET", "/health", None, good)[0] == 200
    assert server.request("POST", "/v1/responses", {"input": "hi"}, good)[0] == 200 and len(stub_turns) == 1


def test_apk_needs_no_token_so_a_first_install_and_a_bookmark_work(br, server, tmp_path):
    (tmp_path / "app.apk").write_bytes(b"build")
    reconfigure(br, token="s3cret-token", apk_path=tmp_path / "app.apk")
    assert server.request("GET", "/apk")[0:2] == (200, b"build")
    assert server.request("GET", "/apk?token=nope")[0] == 200
    assert server.request("GET", "/health?token=s3cret-token")[0] == 401   # every other route keeps the token


def test_no_token_means_no_check(br, server):
    assert server.request("GET", "/health")[0] == 200


# ---------------------------------------------------------------- camera look

def test_look_good_answer_saved_logged_and_noted(br, known_session):
    fn = _fn(GOOD)
    code, out = br.handle_look(_look_body(), "v39", look_fn=fn)
    assert code == 200 and out["say"] == "The left one." and out["frame"] == [1024, 768] and len(fn.calls) == 1
    assert fn.calls[0]["model"] == "sonnet" and "1024 x 768" in fn.calls[0]["prompt"] and "garden spray" in fn.calls[0]["prompt"]
    assert Path(out["saved"][0]).read_bytes().startswith(b"\xff\xd8")
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert rec["kind"] == "look" and rec["cost_usd"] == 0.01 and rec["tokens"] == {"input_tokens": 3, "output_tokens": 40}
    assert br.camera_note(SID).startswith("[camera] I looked: The left one.")


def test_look_retry_then_speak_without_drawing(br, known_session):
    off = {**GOOD, "boxes": [{"label": "x", "box": [900, 50, 1300, 400], "confidence": 0.8}]}
    fn = _fn(off, GOOD)
    code, out = br.handle_look(_look_body(), look_fn=fn)
    assert code == 200 and len(fn.calls) == 2 and "inside the 1024 x 768 frame" in fn.calls[1]["prompt"]
    code, out = br.handle_look(_look_body(), look_fn=_fn(off, off))
    assert code == 200 and out["say"] == "The left one." and out["boxes"] == []


def test_look_retry_timeout_keeps_the_first_answer(br, known_session):
    off = {**GOOD, "boxes": [{"label": "x", "box": [900, 50, 1300, 400], "confidence": 0.8}]}
    code, out = br.handle_look(_look_body(), look_fn=_fn(off, subprocess.TimeoutExpired("claude", 40)))
    assert code == 200 and out["say"] == "The left one." and out["boxes"] == []


def test_a_cli_failure_is_never_fed_back_to_the_model_as_broken_rules(br, known_session):
    fn = _fn(RuntimeError("claude exited 1: rate limited"), GOOD)
    code, out = br.handle_look(_look_body(), look_fn=fn)
    assert code == 200 and out["say"] == "The left one."
    assert fn.calls[1]["prompt"] == fn.calls[0]["prompt"] and "broke these rules" not in fn.calls[1]["prompt"]


def test_a_cli_failure_on_the_retry_keeps_the_real_contract_problems(br, known_session):
    off = {**GOOD, "boxes": [{"label": "x", "box": [900, 50, 1300, 400], "confidence": 0.8}]}
    code, out = br.handle_look(_look_body(), look_fn=_fn(off, RuntimeError("claude exited 1")))
    assert code == 200 and out["boxes"] == []
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert any("frame" in p for p in rec["contract_problems"]) and rec["cli_errors"] == ["claude exited 1"]
    code, out = br.handle_look(_look_body(), look_fn=_fn(RuntimeError("a"), RuntimeError("b")))
    assert code == 502 and json.loads(br.TURNS_LOG.read_text().splitlines()[-1])["error"] == "a; b"


def test_look_failures(br, known_session):
    assert br.handle_look(_look_body(), look_fn=_fn(subprocess.TimeoutExpired("claude", 40)))[0] == 504
    assert br.handle_look(_look_body(), look_fn=_fn(RuntimeError("rc=1"), {"say": ""}))[0] == 502
    assert br.handle_look({"width": 10}, look_fn=_fn())[0] == 400
    assert not br.IMAGE_DIR.exists() and br.look.CAMERA_NOTES == {}
    code, out = br.handle_look(_look_body(question="what's on my calendar"),
                               look_fn=_fn({**GOOD, "boxes": [], "request": "ask_assistant"}))
    assert code == 200 and out["saved"] == [] and br.look.CAMERA_NOTES == {}


def test_validate_look_contract_and_edge_slack(br):
    clean, problems = br.look.validate_look(GOOD, 1024, 768)
    assert problems == []
    clean, problems = br.look.validate_look({**GOOD, "boxes": GOOD["boxes"] * 7}, 1024, 768)
    assert len(clean["boxes"]) == 6 and "7 boxes" in problems[0]
    near = {**GOOD, "boxes": [{"label": "a", "box": [-20, 10, 1040, 780], "confidence": 0.9}]}
    assert br.look.validate_look(near, 1024, 768)[0]["boxes"][0]["box"] == [0, 10, 1024, 768]
    for bad in ({**GOOD, "request": "zoom"}, {**GOOD, "crop": [0, 0, 2000, 10]}, {**GOOD, "say": " "},
                {**GOOD, "boxes": [{"box": [0, 0, True, 10], "confidence": 0.5}]}):
        assert br.look.validate_look(bad, 1024, 768)[1], bad


def test_look_frame_never_enters_the_session(br, server, stub_turns, known_session, monkeypatch):
    monkeypatch.setattr(br.look, "_default_look", _fn(GOOD))
    monkeypatch.setattr(br.Session, "_spawn", lambda self: pytest.fail("a look must never spawn a session"))
    status, raw, _ = server.request("POST", "/v1/look", _look_body())
    assert status == 200 and json.loads(raw)["say"] == "The left one." and stub_turns == []
    server.request("POST", "/v1/responses", {"input": "is it safe for pets", "previous_response_id": SID})
    assert not stub_turns[0]["images"] and "[camera] I looked: The left one." in stub_turns[0]["text"]
    assert FRAME not in stub_turns[0]["text"]
    for _ in range(5):
        br.look.queue_camera_note(SID, "again", [])
    br.look.queue_camera_note("99999999-2222-4333-8444-555555555555", "stranger", [])
    assert list(br.look.CAMERA_NOTES) == [SID] and br.camera_note(SID).count("\n") == 2


def test_look_crop_box_is_validated(br, known_session):
    frame = _look_body()
    for bad in ("x", [1, 2, 3], [1, 2, "a", 4], [1, 2, True, 4], [1, 2, float("nan"), 4], {"a": 1}):
        body = {**frame, "crop": {"image": frame["image"], "box": bad}}
        fn = _fn(GOOD)
        code, out = br.handle_look(body, look_fn=fn)
        assert code == 400 and "crop.box" in out["error"] and fn.calls == [], bad
    body = {**frame, "crop": {"image": frame["image"], "box": [10, 10, 200, 200]}}
    assert br.handle_look(body, look_fn=_fn(GOOD))[0] == 200
    body = {**frame, "crop": {"image": frame["image"]}}
    assert br.handle_look(body, look_fn=_fn(GOOD))[0] == 200


def test_handler_has_a_socket_timeout(br):
    assert br.Handler.timeout == 120


# ---------------------------------------------------------------- a real Session against a fake claude binary

@pytest.fixture
def fake_bin(br, tmp_path, monkeypatch):
    log = tmp_path / "claude-starts.jsonl"
    script = Path(__file__).with_name("fake_claude.py")
    wrapper = tmp_path / "claude"
    wrapper.write_text(f"#!/bin/sh\nexec {sys.executable} {script} \"$@\"\n")
    wrapper.chmod(0o755)
    monkeypatch.setenv("FAKE_CLAUDE_LOG", str(log))
    work = tmp_path / "work"
    work.mkdir()
    reconfigure(br, claude_bin=str(wrapper), workdir=work)
    yield log
    for s in list(br.SESSIONS.values()):
        s.kill()


def _starts(log):
    return [json.loads(x) for x in log.read_text().splitlines()]


def test_real_session_streams_resumes_and_respawns(br, server, fake_bin, tmp_path):
    '''
    The whole path with a process on the other end: argv and cwd, the space between text
    blocks, tool capture, cost per turn from the cumulative total, one process for two turns,
    and --resume after the process is gone.
    '''
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "hello"})
    ev = sse_events(raw)
    sid = ev[0][1]["id"]
    assert "".join(d["delta"] for e, d in ev if e == "response.output_text.delta") == "All good."  # the lead-in before the tool call is dropped (turntext)
    assert ev[-1][0] == "response.completed"
    (start,) = _starts(fake_bin)
    a = start["argv"]
    assert start["cwd"] == str(tmp_path / "work") and a[a.index("--model") + 1] == "haiku"
    assert a[-2:] == ["--session-id", sid] and "--settings" not in a
    assert a[a.index("--append-system-prompt") + 1].startswith("VOICE MODE. Your name is Assistant.")
    rec = json.loads(br.TURNS_LOG.read_text())
    assert rec["tools"] == ["Bash"] and rec["tool_inputs"] == ['Bash: {"command": "ls"}'] and rec["cost_usd"] == 0.5
    server.request("POST", "/v1/responses", {"input": "again", "previous_response_id": sid})
    assert len(_starts(fake_bin)) == 1                                         # the same warm process
    assert json.loads(br.TURNS_LOG.read_text().splitlines()[-1])["cost_usd"] == 0.5   # not the running total
    br.SESSIONS[sid].kill()                                                    # idle reap
    server.request("POST", "/v1/responses", {"input": "later", "previous_response_id": sid})
    assert _starts(fake_bin)[-1]["argv"][-2:] == ["--resume", sid]


def test_real_session_crash_is_response_failed_and_a_purged_transcript_restarts(br, server, fake_bin, monkeypatch):
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "please crash"})
    ev = sse_events(raw)
    sid = ev[0][1]["id"]
    assert ev[-1][0] == "response.failed" and "simulated crash" in ev[-1][1]["response"]["error"]["message"]
    monkeypatch.setenv("FAKE_CLAUDE_PURGED", sid)
    status, raw, _ = server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": sid})
    assert sse_events(raw)[-1][0] == "response.completed"
    assert [s["argv"][-2] for s in _starts(fake_bin)] == ["--session-id", "--resume", "--session-id"]


def test_real_session_with_the_gate_passes_settings_and_arms_on_yes(br, server, fake_bin):
    reconfigure(br, confirm_gate=True)
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "rename the folder"})
    sid = sse_events(raw)[0][1]["id"]
    a = _starts(fake_bin)[0]["argv"]
    assert "confirm_gate.py" in a[a.index("--settings") + 1] and not (br.CONFIRM_DIR / sid).exists()
    assert "A hook enforces this" in a[a.index("--append-system-prompt") + 1]
    server.request("POST", "/v1/responses", {"input": "sure", "previous_response_id": sid}, {"x-app-version": "v40"})
    assert (br.CONFIRM_DIR / sid).exists()      # "[App v40] [time] sure" is a yes


# ---------------------------------------------------------------- dropped clients

def test_a_dropped_client_is_one_log_line_not_a_traceback(br, caplog, capsys, monkeypatch):
    """2026-10-29 16:28:01: the stdlib printed a socketserver traceback for a plain ConnectionResetError."""
    monkeypatch.setattr(br.log, "disabled", False)  # the shared fixture silences the bridge log
    srv = br.QuietServer(("127.0.0.1", 0), br.Handler)
    try:
        for exc in (ConnectionResetError(104, "Connection reset by peer"), BrokenPipeError(32, "Broken pipe"), TimeoutError("t")):
            try:
                raise exc
            except Exception:
                with caplog.at_level("INFO", logger="wakelark-bridge"):
                    srv.handle_error(None, ("100.64.0.2", 5555))
        assert capsys.readouterr().err == ""
        assert sum("dropped the connection" in r.getMessage() for r in caplog.records) == 3
    finally:
        srv.server_close()


def test_a_real_handler_bug_still_gets_the_traceback(br, capsys):
    srv = br.QuietServer(("127.0.0.1", 0), br.Handler)
    try:
        try:
            raise ValueError("a real bug")
        except ValueError:
            srv.handle_error(None, ("100.64.0.2", 5555))
        assert "ValueError: a real bug" in capsys.readouterr().err
    finally:
        srv.server_close()


# ---------------------------------------------------------------- watch mode (camera on a tripod)

QUIET = {"say": "", "speak": False, "boxes": [], "arrow": None, "request": None, "crop": None}


def test_watch_uses_the_watch_model_and_a_silent_frame_leaves_no_trace(br, known_session):
    fn = _fn(QUIET)
    code, out = br.handle_look(_look_body(mode="watch", question=""), "v43", look_fn=fn)
    assert code == 200 and out["speak"] is False and out["say"] == "" and out["saved"] == []
    assert fn.calls[0]["model"] == br.CFG.watch_model == "haiku" and len(fn.calls) == 1
    assert "worth interrupting for" in fn.calls[0]["prompt"]
    assert not br.IMAGE_DIR.exists() and br.look.CAMERA_NOTES == {}
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert rec["mode"] == "watch" and rec["spoke"] is False and rec["images"] == []


def test_watch_remark_is_saved_noted_and_costed(br, known_session):
    fn = _fn(GOOD)
    code, out = br.handle_look(_look_body(mode="watch", question="", quiet=True), look_fn=fn)
    assert code == 200 and out["say"] == "The left one." and out["cost_usd"] == 0.01
    assert "safety problem" in fn.calls[0]["prompt"] and "mistake, a missed step" not in fn.calls[0]["prompt"]
    assert Path(out["saved"][0]).exists() and br.camera_note(SID).startswith("[camera] I looked:")


def test_find_mode_still_needs_a_say_and_ignores_speak_false(br, known_session):
    code, out = br.handle_look(_look_body(), look_fn=_fn(QUIET, QUIET))
    assert code == 502
    assert br.look.validate_look(QUIET, 1024, 768)[1], "outside watch mode an empty say is a broken answer"
    assert br.look.validate_look(QUIET, 1024, 768, watch=True)[1] == []
    assert br.look.validate_look({**QUIET, "boxes": GOOD["boxes"]}, 1024, 768, watch=True)[0]["boxes"] == []


def test_watch_prompt_loud_and_quiet_differ(br):
    loud, quiet = br.look.watch_prompt("user: drone frame", 1024, 768), br.look.watch_prompt("user: drone frame", 1024, 768, quiet=True)
    assert "drone frame" in loud and loud != quiet and "missed step" in loud and "missed step" not in quiet


def test_watch_answer_without_a_speak_key_and_no_words_is_silence_not_a_retry(br, known_session):
    fn = _fn({"say": "", "boxes": [], "request": None, "crop": None})
    code, out = br.handle_look(_look_body(mode="watch", question=""), look_fn=fn)
    assert code == 200 and out["speak"] is False and len(fn.calls) == 1
    assert "speak" in br.look.LOOK_SCHEMA["required"]


ZOOM = {**GOOD, "say": "Zooming in.", "boxes": [], "request": "zoom_to", "crop": [400, 300, 520, 360]}


def test_zoom_to_is_a_request_with_a_target_and_is_not_kept_or_noted(br, known_session):
    fn = _fn(ZOOM)
    code, out = br.handle_look(_look_body(question="what does that sign say"), look_fn=fn)
    assert code == 200 and out["request"] == "zoom_to" and out["crop"] == [400, 300, 520, 360]
    assert "zoom_to" in fn.calls[0]["prompt"] and "never ask for zoom_to" not in fn.calls[0]["prompt"]
    assert out["saved"] == [] and br.look.CAMERA_NOTES == {}


def test_zoom_to_without_a_target_is_retried_then_refused(br, known_session):
    bare = {**ZOOM, "crop": None}
    fn = _fn(bare, bare)
    code, out = br.handle_look(_look_body(), look_fn=fn)
    assert code == 502 and len(fn.calls) == 2 and "zoom_to needs crop" in fn.calls[1]["prompt"]
    assert br.look.validate_look(ZOOM, 1024, 768)[1] == []
    assert br.look.validate_look({**bare, "boxes": GOOD["boxes"]}, 1024, 768)[1] == []


def test_a_zoomed_picture_never_asks_to_zoom_again(br, known_session):
    fn = _fn({**ZOOM, "say": "The plate reads ABC 123."})
    code, out = br.handle_look(_look_body(zoomed=True), look_fn=fn)
    assert code == 200 and out["request"] is None and out["crop"] is None
    assert "never ask for zoom_to or closer again" in fn.calls[0]["prompt"]
    clean, problems = br.look.validate_look({**GOOD, "request": "closer", "crop": [0, 0, 10, 10]}, 1024, 768, zoomed=True)
    assert problems == [] and clean["request"] is None and clean["crop"] is None
    assert "zoom_to" in br.look.LOOK_REQUESTS


def test_real_session_masks_coordinates_in_tool_inputs_and_the_turn_log(br, server, fake_bin):
    server.request("POST", "/v1/responses", {"input": "nearest gas station"}, {"x-location": "40.69,-74.04;acc=15;age=20"})
    raw = br.TURNS_LOG.read_text()
    rec = json.loads(raw.splitlines()[-1])
    assert "40.69" not in raw and "74.04" not in raw
    assert "[location] <location> (±15 m, 20 s old)" in rec["user"]
    assert rec["tool_inputs"] and all("<location>" in t for t in rec["tool_inputs"])


# ---------------------------------------------------------------- v53: roles, short answers, burst looks

LONG_SAY = ("Grab the Rust-Oleum cold galvanizing compound on the left. It is the grey can at eye level. "
            "Shake it for a full minute, then spray two light coats ten minutes apart.")


@pytest.mark.parametrize("text, spoken, rest", [
    ("One. Two. Three.", "One. Two.", "Three."),
    ("Only one sentence", "Only one sentence", ""),
    ("One. Two.", "One. Two.", ""),
    ("Is it grey? Yes! Then shake it.", "Is it grey? Yes!", "Then shake it."),
    ("Use the 2.5 mm tip. Hold it close. Spray twice.", "Use the 2.5 mm tip. Hold it close.", "Spray twice."),
    ("Set it for 7 a.m. Then wait. Next step. Last one.", "Set it for 7 a.m. Then wait. Next step.", "Last one."),
    ("Made in the U.S. Check the label. Done here. More.", "Made in the U.S. Check the label. Done here.", "More."),
    ("Ask Dr. Lee about it. She knows. And more.", "Ask Dr. Lee about it. She knows.", "And more."),
    ("It is cheap. but not the best one. Then buy it. Extra.", "It is cheap. but not the best one. Then buy it.", "Extra."),
    ("", "", ""),
])
def test_split_say_keeps_two_sentences(br, text, spoken, rest):
    assert br.look.split_say(text) == (spoken, rest)


def test_look_say_is_capped_and_the_rest_becomes_detail(br, known_session):
    fn = _fn({**GOOD, "say": LONG_SAY, "detail": "Cold galvanizing compound is zinc rich."})
    code, out = br.handle_look(_look_body(), look_fn=fn)
    assert code == 200 and len(fn.calls) == 1  # a cap is a fix, never a retry
    assert out["say"] == "Grab the Rust-Oleum cold galvanizing compound on the left. It is the grey can at eye level."
    assert out["detail"].startswith("Shake it for a full minute") and out["detail"].endswith("zinc rich.")
    assert br.camera_note(SID).count("Shake it") == 1  # the main assistant gets the whole answer
    short = br.handle_look(_look_body(), look_fn=_fn(GOOD))[1]
    assert short["detail"] == ""


def test_look_box_roles_and_frames_are_normalised(br, known_session):
    boxes = [{"label": "a", "box": [10, 10, 100, 100], "confidence": 0.9, "role": "pick"},
             {"label": "b", "box": [110, 10, 200, 100], "confidence": 0.9, "role": "avoid", "frame": 2},
             {"label": "c", "box": [210, 10, 300, 100], "confidence": 0.9, "role": "best", "frame": 9},
             {"label": "d", "box": [310, 10, 400, 100], "confidence": 0.9, "role": None, "frame": "x"},
             {"label": "e", "box": [410, 10, 500, 100], "confidence": 0.9, "frame": 0}]
    clean, problems = br.look.validate_look({**GOOD, "boxes": boxes}, 1024, 768, frames=3)
    assert problems == []
    assert [(b["role"], b["frame"]) for b in clean["boxes"]] == [("pick", 1), ("avoid", 2), ("other", 3), ("other", 1), ("other", 1)]
    single, _ = br.look.validate_look({**GOOD, "boxes": boxes}, 1024, 768)
    assert {b["frame"] for b in single["boxes"]} == {1}


def test_look_prompt_teaches_roles_short_say_and_detail(br):
    p = br.look.look_prompt("which primer", "", 1024, 768)
    assert '"pick"' in p and '"avoid"' in p and "at most two short spoken sentences" in p and "- detail:" in p
    assert "Images 1 to" not in p
    many = br.look.look_prompt("which primer", "", 1024, 768, frames=3)
    assert "Images 1 to 3" in many and "frame number" in many and "never ask for zoom_to" in many.lower()


def test_burst_look_sends_all_frames_in_one_call(br, known_session):
    frames = [base64.b64encode(b"\xff\xd8 frame %d \xff\xd9" % i).decode() for i in range(3)]
    answer = {**GOOD, "boxes": [{"label": "pick", "box": [10, 10, 100, 100], "confidence": 0.9, "role": "pick", "frame": 2}],
              "request": "zoom_to", "crop": [10, 10, 100, 100]}
    fn = _fn(answer)
    code, out = br.handle_look(_look_body(images=frames), look_fn=fn)
    assert code == 200 and len(fn.calls) == 1 and len(fn.calls[0]["images"]) == 3
    assert "Images 1 to 3" in fn.calls[0]["prompt"]
    assert out["boxes"][0]["frame"] == 2 and out["boxes"][0]["role"] == "pick"
    assert out["request"] is None and out["crop"] is None  # no single view to zoom after a pan
    assert len(out["saved"]) == 3
    # one frame in "images", the single "image" form, and a crop with several frames
    one = br.handle_look(_look_body(images=frames[:1]), look_fn=_fn(GOOD))
    assert one[0] == 200 and len(one[1]["saved"]) == 1
    fn2 = _fn(GOOD)
    br.handle_look(_look_body(images=frames, crop={"image": FRAME, "box": [0, 0, 10, 10]}), look_fn=fn2)
    assert len(fn2.calls[0]["images"]) == 3


def test_burst_look_rejects_too_many_or_bad_frames(br, known_session):
    ok = base64.b64encode(b"\xff\xd8 x \xff\xd9").decode()
    assert br.handle_look(_look_body(images=[ok] * 5), look_fn=_fn())[0] == 400
    assert br.handle_look(_look_body(images=[ok, 7]), look_fn=_fn())[0] == 400
    assert br.handle_look(_look_body(images=[ok, "%%%"]), look_fn=_fn())[0] == 400
    assert br.handle_look(_look_body(images=[ok] * 4), look_fn=_fn(GOOD))[0] == 200


def test_watch_look_stays_single_frame(br, known_session):
    ok = base64.b64encode(b"\xff\xd8 x \xff\xd9").decode()
    fn = _fn({"say": "The vice is loose.", "speak": True, "boxes": [], "arrow": None, "request": None, "crop": None})
    code, _ = br.handle_look(_look_body(mode="watch", images=[ok, ok]), look_fn=fn)
    assert code == 200 and len(fn.calls[0]["images"]) == 1


def test_photo_turn_text_one_photo_is_unchanged_and_a_pan_names_its_frames(br):
    one = br.photo_turn_text("rename it", ["/tmp/a.jpg"])
    assert one == "rename it\n\n[Photo attached from the phone, saved at /tmp/a.jpg]"
    assert br.photo_turn_text("", ["/tmp/a.jpg"]).startswith("What do you see in this photo?\n\n[Photo attached")
    four = br.photo_turn_text("take a look at this", [f"/tmp/{i}.jpg" for i in range(4)])
    assert four.startswith("take a look at this\n\n[4 photos attached from the phone, frames of one scene taken while it panned, in the order taken, saved at /tmp/0.jpg, /tmp/1.jpg")
    assert br.photo_turn_text("", ["/tmp/a.jpg", "/tmp/b.jpg"]).startswith("What do you see in these photos?")


def test_parse_input_keeps_every_attached_frame_in_order(br):
    part = lambda n: {"type": "input_image", "image_url": "data:image/jpeg;base64,QUJD" + "A" * n}
    body = {"input": [{"role": "user", "content": [{"type": "input_text", "text": "take a look at this"}, part(0), part(4), part(8), part(12)]}]}
    text, images = br.parse_input(body)
    assert text == "take a look at this" and [b for _, b in images] == ["QUJD" + "A" * n for n in (0, 4, 8, 12)]



# ---------------------------------------------------------------- desk test rig (app test mode)

def test_test_run_header_labels_the_turn_and_the_clip(br, server, stub_turns):
    server.request("POST", "/v1/responses", {"input": "what time is it"}, {"x-test-run": "run-7"})
    server.request("POST", "/v1/responses", {"input": "and now"})
    server.request("POST", "/v1/responses", {"input": "bad id"}, {"x-test-run": "bad id;x"})
    real, plain, bad = (json.loads(x) for x in br.TURNS_LOG.read_text().splitlines())
    assert real["test"] is True and real["test_run"] == "run-7"
    assert "test" not in plain and "test_run" not in plain          # a real turn on the same bridge stays unlabelled
    assert "test_run" not in bad                                    # an unsafe value is dropped, not recorded
    server.request("POST", "/v1/wakeclip", raw=b"\x00\x01" * 1600, headers={"x-test-run": "run-7"})
    server.request("POST", "/v1/wakeclip", raw=b"\x00\x01" * 1600)
    plain_clip = [json.loads(x) for x in (br.WAKE_CLIP_DIR / "index.jsonl").read_text().splitlines()]
    assert len(plain_clip) == 1 and "test_run" not in plain_clip[0]   # a test clip never joins the real voices
    test_clip = [json.loads(x) for x in (br.WAKE_CLIP_DIR / "test-clips.jsonl").read_text().splitlines()]
    assert [c["test_run"] for c in test_clip] == ["run-7"]


@pytest.mark.parametrize("value,want", [("run-1", "run-1"), (" r.2_x ", "r.2_x"), ("", None), (None, None), ("a b", None),
                                         ("-x", None), ("a" * 41, None), ("a" * 40, "a" * 40), ("a\r\nb", None)])
def test_test_run_id_table(br, value, want):
    assert br.test_run_id({"x-test-run": value} if value is not None else {}) == want


# ---------------------------------------------------------------- v62 phase 4: comparing two frames, "next" step

def test_compare_look_sends_the_earlier_and_the_live_frame_and_says_which_is_which(br, known_session):
    frames = [base64.b64encode(b"\xff\xd8 frame %d \xff\xd9" % i).decode() for i in range(2)]
    answer = {**GOOD, "say": "The earlier one is cheaper.",
              "boxes": [{"label": "earlier", "box": [10, 10, 100, 100], "confidence": 0.9, "role": "pick", "frame": 1}]}
    fn = _fn(answer)
    code, out = br.handle_look(_look_body(images=frames, compare=True, question="this one or the one before"), look_fn=fn)
    assert code == 200 and len(fn.calls) == 1 and len(fn.calls[0]["images"]) == 2
    assert "earlier view" in fn.calls[0]["prompt"] and "image 2 is what the phone sees now" in fn.calls[0]["prompt"]
    assert "panned" not in fn.calls[0]["prompt"]
    assert out["boxes"][0]["frame"] == 1 and out["request"] is None
    # a pan of two frames, a compare flag on one frame, or on a watch frame: the ordinary prompts
    fn2 = _fn(GOOD)
    br.handle_look(_look_body(images=frames), look_fn=fn2)
    assert "panned" in fn2.calls[0]["prompt"]
    fn3 = _fn(GOOD)
    br.handle_look(_look_body(compare=True), look_fn=fn3)
    assert "earlier view" not in fn3.calls[0]["prompt"]


def test_next_step_is_kept_short_and_old_answers_still_validate(br, known_session):
    clean, problems = br.look.validate_look({**GOOD, "next": "  Now the   second shelf. " + "x" * 300}, 1024, 768)
    assert problems == [] and clean["next"].startswith("Now the second shelf.") and len(clean["next"]) <= br.look.LOOK_NEXT_MAX
    for bad in (None, 5, ["a"]):
        assert br.look.validate_look({**GOOD, "next": bad}, 1024, 768)[0]["next"] == ""
    assert br.look.validate_look(GOOD, 1024, 768)[0]["next"] == ""  # a model that never heard of "next"
    assert "- next:" in br.look.look_prompt("which one", "", 1024, 768)
    code, out = br.handle_look(_look_body(), look_fn=_fn({**GOOD, "next": "Now the second shelf."}))
    assert code == 200 and out["next"] == "Now the second shelf."
    assert "Now the second shelf." in br.camera_note(SID)
