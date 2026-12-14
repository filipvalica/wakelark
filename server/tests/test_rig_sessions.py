"""Desk rig: a throwaway claude conversation per test run, kept apart from the real session and the wake-clip index."""
import json
import time

from conftest import SID, reconfigure, sse_events

PHONE = "99999999-2222-4333-8444-555555555555"


def rig(run="run-1"):
    return {"x-test-run": run}


def completed_id(raw):
    return dict(sse_events(raw))["response.completed"]["id"]


# ---------------------------------------------------------------- desk rig: a throwaway conversation per run

def test_rig_turns_run_in_their_own_session_and_report_the_phones_id(br, server, stub_turns, known_session):
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": SID}, rig())
    rig_id = br.RIG_SESSIONS["run-1"]
    assert rig_id != SID and completed_id(raw) == SID           # the phone keeps its own conversation id
    assert dict(sse_events(raw))["response.created"]["id"] == SID
    _, raw2, _ = server.request("POST", "/v1/responses", {"input": "again", "previous_response_id": SID}, rig())
    assert br.RIG_SESSIONS["run-1"] == rig_id and completed_id(raw2) == SID   # one throwaway session per run
    assert len(br.load_sessions()) == 2


def test_a_new_run_gets_a_new_throwaway_and_the_end_of_the_run_returns_to_the_real_session(br, server, stub_turns, known_session):
    server.request("POST", "/v1/responses", {"input": "a", "previous_response_id": SID}, rig("run-1"))
    server.request("POST", "/v1/responses", {"input": "b", "previous_response_id": SID}, rig("run-2"))
    assert br.RIG_SESSIONS["run-1"] != br.RIG_SESSIONS["run-2"]
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "c", "previous_response_id": SID})
    assert completed_id(raw) == SID and br.SESSIONS[SID].reported_id is None


def test_a_new_conversation_on_the_phone_gives_the_run_a_fresh_rig_session(br, server, stub_turns, known_session):
    # adb `new` in test mode clears the phone's id: the rig sends it at each group start, so one group's history never steers the next
    server.request("POST", "/v1/responses", {"input": "a", "previous_response_id": SID}, rig())
    first = br.RIG_SESSIONS["run-1"]
    server.request("POST", "/v1/responses", {"input": "b", "previous_response_id": SID}, rig())
    assert br.RIG_SESSIONS["run-1"] == first                     # steps inside a group share one conversation
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "c"}, rig())
    fresh = br.RIG_SESSIONS["run-1"]
    assert fresh not in (first, SID) and completed_id(raw) == fresh
    server.request("POST", "/v1/responses", {"input": "d", "previous_response_id": fresh}, rig())
    assert br.RIG_SESSIONS["run-1"] == fresh                     # and the next group's steps share the fresh one


def test_a_rig_marker_file_no_longer_makes_a_rig_turn(br, server, stub_turns, known_session):
    (br.CFG.log_dir).mkdir(parents=True, exist_ok=True)
    (br.CFG.log_dir / "rig-run.json").write_text(json.dumps({"run": "old", "until": time.time() + 300}))
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": SID})
    assert completed_id(raw) == SID and "old" not in br.RIG_SESSIONS and br.SESSIONS[SID].reported_id is None


def test_rig_turns_get_no_status_note_and_no_messages(br, server, stub_turns, known_session, tmp_path):
    status = tmp_path / "status.md"
    status.write_text("TELL: a new build is up")
    reconfigure(br, status_file=status)
    br.inbox_append({"id": "m1", "app": "sms", "sender": "Sam", "text": "hi", "status": "announced"})
    server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": SID}, {"x-share-messages": "1", **rig()})
    assert "[status]" not in stub_turns[0]["text"] and "[messages]" not in stub_turns[0]["text"]
    server.request("POST", "/v1/responses", {"input": "hello", "previous_response_id": SID}, {"x-share-messages": "1"})
    assert "[status]" in stub_turns[1]["text"]                  # a test run did not use up the note


def test_a_rig_run_keeps_wake_clips_out_of_the_real_index(br, server, known_session):
    status, body, _ = server.request("POST", "/v1/wakeclip", raw=b"\x00\x01" * 1600, headers=rig())
    assert status == 200 and json.loads(body)["file"] is None
    assert not (br.WAKE_CLIP_DIR / "index.jsonl").exists()
    assert (br.WAKE_CLIP_DIR / "test-clips.jsonl").exists()


def test_a_rig_reply_miss_clip_is_kept_apart_from_real_voices(br, server, known_session):
    pcm = b"\x00\x01" * 16000
    status, body, _ = server.request("POST", "/v1/wakeclip", raw=pcm, headers={**rig(), "x-clip-kind": "reply-miss", "x-clip-meta": "seconds 1-20"})
    name = json.loads(body)["file"]
    assert status == 200 and name.startswith("test/") and name.endswith("_reply-miss.wav")
    import wave
    with wave.open(str(br.WAKE_CLIP_DIR / name)) as w:
        assert w.getframerate() == 16000 and w.getnframes() == 16000
    assert not (br.WAKE_CLIP_DIR / "index.jsonl").exists()          # never joins the real voices
    line = json.loads((br.WAKE_CLIP_DIR / "test-clips.jsonl").read_text().splitlines()[-1])
    assert line["file"] == name and line["meta"] == "seconds 1-20"
    stale = br.WAKE_CLIP_DIR / "test" / "2000-01-01"
    stale.mkdir()
    server.request("POST", "/v1/wakeclip", raw=pcm, headers={**rig(), "x-clip-kind": "reply-miss"})
    assert not stale.exists()                                        # rig clips are pruned like real ones
