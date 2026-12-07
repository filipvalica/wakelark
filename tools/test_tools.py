"""Tests for the emulator smoke test's helpers (stub_bridge.py, emu_logcheck.py). Run from the repo root:
   python3 -m pytest -q tools/test_tools.py
"""
import json
import sys
import threading
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import emu_logcheck as lc  # noqa: E402
import stub_bridge as sb  # noqa: E402

PROMPT = Path(__file__).resolve().parent.parent / "server" / "prompt" / "voice-prompt.md"


def test_examples_are_read_from_the_prompt_with_placeholders_filled():
    text = "say [[do: play <query> on <app>]], [[do: volume up]], [[do: volume up]], [[do: remind ...]] or [[do: navigate to <name, full address>]]"
    assert sb.directive_examples(text) == ["play some jazz on Spotify", "volume up", "navigate to the hardware store, 12 Main Street"]


def test_the_real_prompt_teaches_enough_forms():
    forms = sb.directive_examples(PROMPT.read_text())
    assert len(forms) >= 20 and "start the stopwatch" in forms and not any("<" in f or "..." in f for f in forms)


def test_reply_is_picked_by_the_utterance():
    stub = sb.Stub(["volume up", "mute"])
    assert stub.reply_for("Stubtest 1") == "Okay. [[do: mute]]"
    assert "[[do:" not in stub.reply_for("hello") and "[[do:" not in stub.reply_for("stubtest 9")


def test_utterance_of_handles_string_and_message_list():
    assert sb.utterance_of({"input": "hi"}) == "hi"
    body = {"input": [{"role": "user", "content": [{"type": "input_text", "text": "a"}, {"type": "input_text", "text": "b"}]}]}
    assert sb.utterance_of(body) == "a b"


def test_http_round_trip():
    stub = sb.Stub(["volume up"])
    srv = ThreadingHTTPServer(("127.0.0.1", 0), sb.make_handler(stub))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{srv.server_address[1]}"
    try:
        assert json.load(urllib.request.urlopen(base + "/health"))["ok"] is True
        post = lambda path, obj: urllib.request.urlopen(urllib.request.Request(base + path, json.dumps(obj).encode(), {"Content-Type": "application/json"}))
        assert json.load(post("/v1/state", {"hash": "abc", "apps": []}))["ok"] is True
        sse = post("/v1/responses", {"input": "stubtest 0", "stream": True}).read().decode()
        deltas = [json.loads(l[6:])["delta"] for l in sse.splitlines() if l.startswith("data: ") and '"delta"' in l]
        assert "".join(deltas) == "Okay. [[do: volume up]]"
        assert "event: response.created" in sse and sse.rstrip().endswith("}") and "event: response.completed" in sse
        paths = [r["path"] for r in json.load(urllib.request.urlopen(base + "/_stub/requests"))]
        assert paths == ["/v1/state", "/v1/responses"]
    finally:
        srv.shutdown()


T = "11-03 10:00:{s:02d}.000  100  100 {lv} {tag}: {msg}"


def log(*rows):
    return [T.format(s=i, lv=lv, tag=tag, msg=msg) for i, (lv, tag, msg) in enumerate(rows)]


def test_clean_log_has_no_findings():
    rows = log(("I", "AndroidSttEngine", "STT trace[1] startListening owner=x"), ("I", "AndroidSttEngine", "STT trace[1] onReadyForSpeech"),
               ("E", "AndroidSttEngine", "STT trace[1] onError code=5 msg=Recognizer client error"))  # a ready listen torn down
    assert lc.scan(rows, "app.wakelark") == []


def test_the_v47_error_5_before_ready_is_found():
    rows = log(("I", "AndroidSttEngine", "STT trace[7] startListening owner=x"), ("E", "AndroidSttEngine", "STT trace[7] onError code=5 msg=Recognizer client error"),
               ("W", "VoiceService", "STT start failed before ready — retrying now, not after the watchdog"))
    found = lc.scan(rows, "app.wakelark")
    assert any("error 5 at start" in f for f in found) and any("never ready" in f for f in found)


def test_crash_anr_and_watchdog_are_found():
    rows = log(("E", "AndroidRuntime", "FATAL EXCEPTION: main"), ("E", "ActivityManager", "ANR in app.wakelark (app.wakelark/.ui.MainActivity)"),
               ("W", "VoiceService", "Ending the conversation with the error tone: a turn was in flight for 30000ms with no speech, reply or job behind it"),
               ("E", "VoiceService", "Wake word error: boom"))
    found = " | ".join(lc.scan(rows, "app.wakelark"))
    for word in ("FATAL", "ANR", "watchdog", "wake listener"):
        assert word in found
