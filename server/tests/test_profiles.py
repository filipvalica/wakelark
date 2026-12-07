"""
Skill profiles (SPEC-wakelark-claude-side 2.1): GET /v1/profiles from a fixed skill folder, the
profile chosen by voice or by metadata.profile, the model switch on a live process (and the
respawn fallback), and the return to the normal model. Each row is a thing the app or a person does.
"""
import json
import time

import pytest

from conftest import SID, reconfigure, sse_events
from test_http import _starts, fake_bin  # noqa: F401  (fixture)
from test_skillroute import _post, _skill, skill_home  # noqa: F401  (fixture)
from wakelark_bridge import skillroute as sr


@pytest.fixture
def folder(skill_home):
    '''A fixed skill folder: mycoach plain, myboard on opus, mystudy that says inherit, a hidden one, a bad model.'''
    root = skill_home / ".claude"
    _skill(root, "myboard", "model: opus\n")
    _skill(root, "mystudy", "model: inherit\n")
    _skill(root, "myhidden", "user-invocable: false\n")
    _skill(root, "mybad", "model: --dangerously\n")
    return skill_home


def test_profiles_are_the_skills_with_their_model(br, server, folder):
    status, raw, headers = server.request("GET", "/v1/profiles")
    assert status == 200 and headers["Content-Type"] == "application/json"
    assert json.loads(raw) == [
        {"name": "mybad", "description": "does mybad", "model": "sonnet"},      # an unsafe model value is ignored
        {"name": "myboard", "description": "does myboard", "model": "opus"},    # the skill's own model wins
        {"name": "mycoach", "description": "does mycoach", "model": "sonnet"},  # WAKELARK_SKILL_MODEL
        {"name": "mycontractor", "description": "does mycontractor", "model": "sonnet"},
        {"name": "mystudy", "description": "does mystudy", "model": "sonnet"},  # inherit means the default
        {"name": "takeanote", "description": "does takeanote", "model": "sonnet"},
    ]
    reconfigure(br, skill_model="haiku")
    assert {p["name"]: p["model"] for p in json.loads(server.request("GET", "/v1/profiles")[1])}["mycoach"] == "haiku"
    reconfigure(br, skills_by_voice=False)
    assert json.loads(server.request("GET", "/v1/profiles")[1]) == []           # the app hides the picker


def test_profiles_need_the_token_like_every_route(br, server, folder):
    reconfigure(br, token="t")
    assert server.request("GET", "/v1/profiles")[0] == 401
    assert server.request("GET", "/v1/profiles", headers={"Authorization": "Bearer t"})[0] == 200


@pytest.mark.parametrize("said,yes", [
    ("back to normal", True), ("Back to normal.", True), ("okay, back to normal please", True), ("go back to normal mode", True),
    ("what is normal", False), ("back to normal temperature", False), ("normal", False), ("", False),
])
def test_back_to_normal_words(said, yes):
    assert sr.is_back_to_normal(said) is yes


def _rows(br):
    return [json.loads(x) for x in br.TURNS_LOG.read_text().splitlines()]


def test_a_voice_skill_runs_on_its_model_until_back_to_normal(br, server, stub_turns, known_session, folder):
    _post(server, "what time is it")
    _post(server, "skill, my board, how do I start")
    _post(server, "and then")
    status, raw, headers = _post(server, "back to normal")
    assert "Okay, back to normal." in raw.decode() and "x-wakelark-profile" not in headers
    _post(server, "thanks")
    assert [(r["model"], r.get("profile")) for r in _rows(br)] == [
        ("haiku", None), ("opus", "myboard"), ("opus", "myboard"), ("haiku", None), ("haiku", None)]
    assert stub_turns[1]["text"].startswith("/myboard how do I start") and stub_turns[2]["text"].startswith("[")  # the follow-up is plain


def test_the_response_names_the_active_profile(br, server, stub_turns, known_session, folder):
    _, raw, headers = _post(server, "skill, my coach, hi")
    created = sse_events(raw)[0][1]
    assert headers["x-wakelark-profile"] == "mycoach" and created["metadata"] == {"profile": "mycoach"} and created["model"] == "sonnet"
    _, raw, headers = _post(server, "more")
    assert headers["x-wakelark-profile"] == "mycoach" and sse_events(raw)[-1][1]["response"]["metadata"] == {"profile": "mycoach"}
    br.SESSIONS[SID].set_profile(None)
    _, raw, headers = _post(server, "plain")
    assert "x-wakelark-profile" not in headers and "metadata" not in sse_events(raw)[0][1] and sse_events(raw)[0][1]["model"] == "haiku"


def test_metadata_profile_picks_once_and_none_clears(br, server, stub_turns, known_session, folder):
    def go(text, profile=None):
        body = {"input": text, "previous_response_id": SID}
        if profile is not None:
            body["metadata"] = {"profile": profile}
        return server.request("POST", "/v1/responses", body)

    go("how do I start", "mycoach")
    go("and then", "mycoach")                      # the app may repeat it on every turn: no second /mycoach
    go("last one", "MyCoach")
    assert stub_turns[0]["text"].startswith("/mycoach how do I start") and not any(t["text"].startswith("/") for t in stub_turns[1:])
    go("different", "myboard")
    assert stub_turns[3]["text"].startswith("/myboard different")
    go("ok", "")                                   # an empty value changes nothing
    go("ok", "none")
    assert [(r["model"], r.get("profile")) for r in _rows(br)] == [
        ("sonnet", "mycoach"), ("sonnet", "mycoach"), ("sonnet", "mycoach"), ("opus", "myboard"), ("opus", "myboard"), ("haiku", None)]
    _, raw, _ = go("hi", "gardening")
    assert "I do not have a skill called gardening" in raw.decode() and len(stub_turns) == 6   # no model turn


def test_a_profile_ends_when_the_speaker_has_been_quiet(br, server, stub_turns, known_session, folder):
    _post(server, "skill, my coach, hi")
    sess = br.SESSIONS[SID]
    sess.last_used -= 11 * 60                      # WAKELARK_PROFILE_IDLE_MINUTES is 10
    _post(server, "a new question")
    assert [r["model"] for r in _rows(br)] == ["sonnet", "haiku"] and sess.profile is None
    reconfigure(br, profile_idle_minutes=30)
    _post(server, "skill, my coach, hi")
    sess.last_used -= 11 * 60
    _post(server, "still talking")
    assert _rows(br)[-1]["model"] == "sonnet"


def test_back_to_normal_without_a_profile_is_an_ordinary_turn(br, server, stub_turns, known_session, folder):
    _post(server, "back to normal")
    assert len(stub_turns) == 1


def test_the_live_process_is_switched_not_respawned_and_the_cost_log_follows(br, server, fake_bin, folder):
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello"})
    sid = sse_events(raw)[0][1]["id"]
    for text in ("skill, my board, hi", "more", "back to normal", "plain"):
        server.request("POST", "/v1/responses", {"input": text, "previous_response_id": sid})
    assert len(_starts(fake_bin)) == 1             # one process the whole time
    turns = [json.loads(x) for x in fake_bin.with_name(fake_bin.name + ".turns").read_text().splitlines()]
    assert [t["model"] for t in turns] == ["haiku", "opus", "opus", "haiku"]   # "back to normal" is answered locally
    assert [r["model"] for r in _rows(br)] == ["haiku", "opus", "opus", "haiku", "haiku"]


def test_a_refused_set_model_respawns_with_resume_and_the_new_model(br, server, fake_bin, folder, monkeypatch):
    monkeypatch.setenv("FAKE_CLAUDE_REFUSE_SET_MODEL", "1")
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "hello"})
    sid = sse_events(raw)[0][1]["id"]
    _, raw, _ = server.request("POST", "/v1/responses", {"input": "skill, my board, hi", "previous_response_id": sid})
    assert sse_events(raw)[-1][0] == "response.completed"
    first, second = _starts(fake_bin)
    a = second["argv"]
    assert a[a.index("--model") + 1] == "opus" and a[-2:] == ["--resume", sid]
    assert br.SESSIONS[sid].proc_model == "opus"
    turns = [json.loads(x)["model"] for x in fake_bin.with_name(fake_bin.name + ".turns").read_text().splitlines()]
    assert turns == ["haiku", "opus"]


def test_the_reply_says_a_skill_ended_and_a_warm_call_does_not_extend_it(br, server, stub_turns, known_session, folder):
    def go(text, profile):
        return server.request("POST", "/v1/responses", {"input": text, "previous_response_id": SID, "metadata": {"profile": profile}})[1]
    go("hi", "mycoach")
    raw = go("back to normal", "mycoach")                      # the app still sends it; the server says it is over
    assert sse_events(raw)[0][1]["metadata"] == {"profile": ""} and br.SESSIONS[SID].profile is None
    go("hi", "mycoach")
    sess = br.SESSIONS[SID]
    sess.last_used -= 11 * 60
    br.warm_session(SID, "test-client", now=time.time() + 100)
    assert sess.profile is None


def test_back_to_normal_as_the_first_words_after_a_skills_tap_ends_it(br, server, stub_turns, known_session, folder):
    # v71 rig: the app named the skill but the server held none yet, so the skill itself answered and the header stayed
    raw = server.request("POST", "/v1/responses", {"input": "back to normal", "previous_response_id": SID, "metadata": {"profile": "mycoach"}})[1]
    assert "Okay, back to normal." in raw.decode() and sse_events(raw)[0][1]["metadata"] == {"profile": ""}
