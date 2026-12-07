"""The pre-turn hook: a command that may answer a turn itself, its failures, and its config."""
import stat
import time

import pytest

from conftest import SID, reconfigure, sse_events
from wakelark_bridge import config


# ---------------------------------------------------------------- the pre-turn hook

def hook_script(tmp_path, body, name="hook.sh"):
    p = tmp_path / name
    p.write_text("#!/bin/sh\n" + body)
    p.chmod(p.stat().st_mode | stat.S_IXUSR)
    return str(p)


def test_pre_turn_hook_answer_replaces_the_model_turn(br, server, stub_turns, known_session, tmp_path):
    reconfigure(br, pre_turn_hook=hook_script(tmp_path, 'read w; [ "$w" = "start the card" ] && echo "Card started." || exit 1'))
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "start the card", "previous_response_id": SID})
    assert "Card started." in dict(sse_events(raw))["response.output_text.delta"]["delta"]
    assert stub_turns == []                                     # the model was never called
    server.request("POST", "/v1/responses", {"input": "something else", "previous_response_id": SID})
    assert len(stub_turns) == 1                                 # exit 1 is an ordinary turn


@pytest.mark.parametrize("body", ["echo ignored; exit 3", "exit 0", "sleep 30"])
def test_pre_turn_hook_failures_fall_through_to_an_ordinary_turn(br, stub_turns, known_session, tmp_path, monkeypatch, body):
    monkeypatch.setattr(br, "PRE_TURN_TIMEOUT_S", 0.3)
    reconfigure(br, pre_turn_hook=hook_script(tmp_path, body))
    t0 = time.monotonic()
    assert br.voice_route(SID, "hello") is None
    assert time.monotonic() - t0 < 5   # the timeout was honoured, not waited out


def test_pre_turn_hook_is_skipped_for_photos_and_a_missing_command_is_harmless(br, tmp_path):
    reconfigure(br, pre_turn_hook=hook_script(tmp_path, "echo hi"))
    assert br.voice_route(SID, "hello", has_images=True) is None
    assert br.voice_route(SID, "hello") == ("reply", "hi")
    reconfigure(br, pre_turn_hook=str(tmp_path / "nope.sh"))
    assert br.voice_route(SID, "hello") is None


def test_pre_turn_hook_config(tmp_path):
    cfg = config.from_env({"WAKELARK_PRE_TURN_HOOK": "my-route.py --flag"}, tmp_path)
    assert cfg.pre_turn_hook == "my-route.py --flag" and config.from_env({}, tmp_path).pre_turn_hook == ""
    with pytest.raises(config.ConfigError):
        config.from_env({"WAKELARK_PRE_TURN_HOOK": "a 'b"}, tmp_path)
    assert any("PRE_TURN_HOOK" in p for p in config.check(config.from_env({"WAKELARK_PRE_TURN_HOOK": "/nonexistent/x"}, tmp_path)))
