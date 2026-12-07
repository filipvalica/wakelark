"""
Skills by voice: the spoken trigger, the deterministic matcher, discovery on disk, the
"Did you mean A or B?" turn, and the bridge wiring. Each table row is a thing a person says.
"""
import json
import time

import pytest

from conftest import SID, reconfigure, sse_events
from wakelark_bridge import skillroute as sr

NAMES = ("mycoach myplanner mychef mycontractor takeanote remind resume save-article shop "
         "brene eta deep-research pm-toolkit:roadmap").split()
SKILLS = [sr.Skill(n) for n in NAMES]


@pytest.mark.parametrize("said,spoken,message,split", [
    ("skill, my coach, how do I start", "my coach", "how do I start", True),
    ("Skill: take a note, buy milk", "take a note", "buy milk", True),
    ("hey skill, shop, a good drill", "shop", "a good drill", True),
    ("use the take a note skill, buy milk", "take a note", "buy milk", True),
    ("use the my coach skill what should I do", "my coach", "what should I do", True),
    ("Please use the shop skill", "shop", "", True),
    ("use skill remind later", "remind later", "", False),
    ("skill my coach how do I start", "my coach how do I start", "", False),
])
def test_trigger_forms(said, spoken, message, split):
    assert sr.parse_trigger(said) == (spoken, message, split)


@pytest.mark.parametrize("said", [
    "", "skills I need", "what skill should I learn", "I use the shop every day", "skill", "skill,  ",
    "my skill is cooking", "use the skill", "tell me about the skill tree",
])
def test_not_a_trigger(said):
    assert sr.parse_trigger(said) is None


@pytest.mark.parametrize("spoken,kind,name", [
    ("my coach", "exact", "mycoach"), ("My-Coach", "exact", "mycoach"), ("take a note", "exact", "takeanote"),
    ("take-a-note", "exact", "takeanote"), ("deep research", "exact", "deep-research"),
    ("save article", "exact", "save-article"), ("my coat", "confirm", "mycoach"),  # a mishearing: confirmed first
    ("coach", "exact", "mycoach"), ("planner", "exact", "myplanner"),          # part of the name
    ("roadmap", "exact", "pm-toolkit:roadmap"), ("resume", "exact", "resume"),
    ("my contract", "confirm", "mycontractor"),                                      # close, not equal: confirmed
    ("my c", "ask", None), ("my con", "ask", None),
    ("gardening", "none", None), ("zzz", "none", None),
])
def test_matcher_table(spoken, kind, name):
    m = sr.resolve(spoken, SKILLS)
    assert m.kind == kind, (spoken, m)
    if name:
        assert m.skill.name == name


def test_ask_names_two_and_none_names_three_closest():
    ask = sr.resolve("my con", SKILLS)
    assert sorted(c.name for c in ask.candidates) == ["mycoach", "mycontractor"]
    assert sr.ask_text(ask.candidates).startswith("Did you mean ") and " or " in sr.ask_text(ask.candidates)
    none = sr.resolve("gardening", SKILLS)
    assert len(none.candidates) == 3
    said = sr.none_text("gardening", none.candidates)
    assert said.startswith("I did not find a skill called gardening. The closest are ")
    assert sr.none_text("x", []) == "I did not find any skills to use."
    assert sr.resolve("anything", []).kind == "none"


def test_exact_beats_a_longer_near_name():
    skills = [sr.Skill("shop"), sr.Skill("shopping-list"), sr.Skill("shopify")]
    assert sr.resolve("shop", skills).skill.name == "shop"


@pytest.mark.parametrize("said,name,message", [
    ("my coach how do I start", "mycoach", "how do I start"),
    ("take a note buy milk", "takeanote", "buy milk"),            # the longer prefix wins over "take"
    ("deep research solar loans", "deep-research", "solar loans"),
    ("planner any news", "myplanner", "any news"),
])
def test_split_without_a_comma(said, name, message):
    m, msg = sr.split_and_resolve(said, SKILLS)
    assert m.kind == "exact" and m.skill.name == name and msg == message


@pytest.mark.parametrize("answer,idx", [
    ("the first one", 0), ("first", 0), ("one", 0), ("the second", 1), ("two", 1), ("the last one", 1),
    ("my coach", 0), ("the contractor", 1), ("my contractor please", 1), ("I meant my coach", 0),
    ("hmm", None), ("what is the weather", None), ("", None),
])
def test_answer_to_did_you_mean(answer, idx):
    assert sr.resolve_choice(answer, ["mycoach", "mycontractor"]) == idx


def test_split_with_a_mishearing_is_confirmed():
    m, msg = sr.split_and_resolve("my coat what now", SKILLS)
    assert m.kind == "confirm" and m.skill.name == "mycoach" and msg == "what now"


def test_low_confidence_match_asks_before_running_and_exact_runs_directly():
    pending = {}
    get = lambda: SKILLS
    assert sr.route_turn("skill, my coat, what now", "s", get, pending, now=10) == ("reply", "Did you mean mycoach?")
    assert pending["s"]["names"] == ["mycoach"]
    assert sr.route_turn("yes", "s", get, pending, now=12) == ("send", "/mycoach what now")
    sr.route_turn("skill, my coat, what now", "s", get, pending, now=20)
    assert sr.route_turn("no", "s", get, pending, now=22) == ("reply", "Okay, dropped it.")
    assert sr.route_turn("skill, my coach, what now", "s", get, pending) == ("send", "/mycoach what now")  # exact: no question
    assert sr.route_turn("skill, my-coach, hi", "s", get, pending) == ("send", "/mycoach hi")


def test_unclear_answer_is_asked_once_then_dropped_and_never_reaches_the_model():
    pending = {}
    get = lambda: SKILLS
    sr.route_turn("skill, my con, plan", "s", get, pending, now=100)
    assert sr.route_turn("yes", "s", get, pending, now=101) == ("reply", "Say mycontractor, mycoach, or cancel.")
    assert "s" in pending
    assert sr.route_turn("um", "s", get, pending, now=102) == ("reply", "Okay, I dropped the skill request.")
    assert "s" not in pending
    assert sr.route_turn("yes", "s", get, pending, now=103) is None            # nothing pending any more
    sr.route_turn("skill, my con, plan", "s", get, pending, now=200)
    sr.route_turn("yes", "s", get, pending, now=201)
    assert sr.route_turn("the first one", "s", get, pending, now=202)[0] == "send"   # the second try can answer
    sr.route_turn("skill, my coat, plan", "s", get, pending, now=300)
    assert sr.route_turn("hmm", "s", get, pending, now=301) == ("reply", "Say yes or cancel.")
    assert sr.route_turn("hmm", "s", get, pending, now=302)[1] == "Okay, I dropped the skill request."


def test_route_turn_flow():
    pending, calls = {}, []
    get = lambda: calls.append(1) or SKILLS
    assert sr.route_turn("what time is it", "s", get, pending) is None and not calls     # skills are not even listed
    assert sr.route_turn("skill, my coach, how do I start", "s", get, pending) == ("send", "/mycoach how do I start")
    assert sr.route_turn("skill, my con, tell me more", "s", get, pending, now=100) == \
        ("reply", "Did you mean mycontractor or mycoach?")
    q = pending["s"]
    assert q["message"] == "tell me more" and len(q["names"]) == 2
    first = q["names"][0]
    assert sr.route_turn("the first one", "s", get, pending, now=110) == ("send", f"/{first} tell me more")
    assert "s" not in pending
    sr.route_turn("skill, my con, again", "s", get, pending, now=200)
    assert sr.route_turn("never mind", "s", get, pending, now=205) == ("reply", "Okay, dropped it.")
    sr.route_turn("skill, my con, again", "s", get, pending, now=300)
    assert sr.route_turn("what is the weather", "s", get, pending, now=305) is None and "s" not in pending   # unrelated: dropped
    sr.route_turn("skill, my con, again", "s", get, pending, now=400)
    assert sr.route_turn("the first one", "s", get, pending, now=400 + sr.PENDING_TTL_S + 1) is None          # stale
    sr.route_turn("skill, my con, one", "a", get, pending, now=500)
    assert "a" in pending and "s" not in pending                                                           # per session
    assert sr.route_turn("skill, gardening, hi", "s", get, pending)[1].startswith("I did not find a skill called gardening")
    assert sr.route_turn("use the shop skill", "s", get, pending) == ("send", "/shop")


def _skill(root, name, front="", sub="skills"):
    d = root / sub / name
    d.mkdir(parents=True)
    (d / "SKILL.md").write_text(f"---\nname: {name}\ndescription: does {name}\n{front}---\nbody\n")


def test_discovery_order_flags_commands_and_plugins(tmp_path):
    work, home, extra = tmp_path / "work", tmp_path / "home", tmp_path / "extra"
    _skill(work / ".claude", "mine")
    _skill(work / ".claude", "dup")
    _skill(home, "dup")                                   # the working folder's copy wins
    _skill(home, "hidden", "user-invocable: false\n")
    _skill(home, "quoted", 'description: "x"\n')
    _skill(extra, "more", sub=".")                        # an extra folder holds <name>/SKILL.md directly
    (home / "commands").mkdir()
    (home / "commands" / "mycoach.md").write_text("---\ndescription: coach\n---\nhi\n")
    (home / "commands" / "notes.txt").write_text("x")
    plug = tmp_path / "plugcache" / "pm-skills" / "pm-toolkit" / "1.0.1"
    _skill(plug, "roadmap")
    (home / "plugins").mkdir()
    (home / "plugins" / "installed_plugins.json").write_text(json.dumps(
        {"version": 2, "plugins": {"pm-toolkit@pm-skills": [{"installPath": str(plug)}]}}))
    (home / "settings.json").write_text(json.dumps({"enabledPlugins": {"pm-toolkit@pm-skills": True}}))
    skills = sr.list_skills(work, home, extra_dirs=[extra / "."])
    names = [s.name for s in skills]
    assert names.count("dup") == 1 and "hidden" not in names
    assert {"mine", "dup", "quoted", "mycoach", "pm-toolkit:roadmap"} <= set(names)
    assert next(s for s in skills if s.name == "dup").path.startswith(str(work))
    no_plug = [s.name for s in sr.list_skills(work, home, plugins=False)]
    assert no_plug and "pm-toolkit:roadmap" not in no_plug
    assert sr.list_skills(tmp_path / "nowhere", tmp_path / "nohome") == []
    (home / "settings.json").write_text(json.dumps({"enabledPlugins": {"pm-toolkit@pm-skills": False}}))
    assert "pm-toolkit:roadmap" not in [s.name for s in sr.list_skills(work, home)]   # switched off in Claude Code
    (home / "plugins" / "installed_plugins.json").write_text("not json")
    assert "mine" in [s.name for s in sr.list_skills(work, home)]


# ---------------------------------------------------------------- the bridge

@pytest.fixture
def skill_home(br, tmp_path, monkeypatch):
    home = tmp_path / "home"
    monkeypatch.setenv("HOME", str(home))
    _skill(home / ".claude", "mycoach")
    _skill(home / ".claude", "mycontractor")
    _skill(home / ".claude", "takeanote")
    br.SKILL_PENDING.clear()
    return home


def _post(server, text, headers=None):
    return server.request("POST", "/v1/responses", {"input": text, "previous_response_id": SID}, headers or {})


def test_spoken_skill_is_sent_as_a_slash_command_first(br, server, stub_turns, known_session, skill_home):
    status, raw, _ = _post(server, "skill, my coach, how do I start", {"x-app-timers": "pasta|240", "x-write-mode": "undo:5"})
    assert status == 200 and sse_events(raw)[-1][0] == "response.completed"
    t = stub_turns[0]["text"]
    assert t.startswith("/mycoach how do I start\n\n")
    assert "how do I start" not in t[len("/mycoach how do I start"):]       # the words are not repeated
    assert "[write-mode] undo 10" in t and "pasta" in t
    rec = json.loads(br.TURNS_LOG.read_text().splitlines()[-1])
    assert rec["user"].startswith("/mycoach how do I start")


def test_ambiguous_skill_is_asked_locally_and_the_answer_is_sent(br, server, stub_turns, known_session, skill_home):
    status, raw, _ = _post(server, "skill, my con, plan my week")
    events = sse_events(raw)
    assert [e for e, _ in events] == ["response.created", "response.output_text.delta", "response.completed"]
    assert events[0][1]["id"] == SID and "Did you mean" in events[1][1]["delta"] and not stub_turns
    status, raw, _ = _post(server, "the first one")
    assert len(stub_turns) == 1 and stub_turns[0]["text"].startswith("/my") and "plan my week" in stub_turns[0]["text"]
    assert br.load_sessions()[SID]["turns"] == 2


def test_unknown_skill_names_the_closest_and_costs_no_model_turn(br, server, stub_turns, known_session, skill_home):
    _, raw, _ = _post(server, "skill, gardening, hi")
    assert "I did not find a skill called gardening. The closest are" in sse_events(raw)[1][1]["delta"] and not stub_turns


def test_switch_off_turns_are_ordinary(br, server, stub_turns, known_session, skill_home):
    reconfigure(br, skills_by_voice=False)
    _post(server, "skill, my coach, hi")
    assert "skill, my coach, hi" in stub_turns[0]["text"] and not stub_turns[0]["text"].startswith("/")


def test_a_broken_skill_folder_never_stops_the_turn(br, server, stub_turns, known_session, skill_home, monkeypatch):
    monkeypatch.setattr(sr, "list_skills", lambda *a, **k: (_ for _ in ()).throw(OSError("boom")))
    status, raw, _ = _post(server, "skill, my coach, hi")
    assert status == 200 and "skill, my coach, hi" in stub_turns[0]["text"]


def test_skill_words_do_not_arm_the_confirm_gate(br):
    br.CONFIRM_DIR.mkdir(parents=True, exist_ok=True)
    assert not br.is_affirmative("/mycoach yes\n\n[write-mode] confirm")
    assert br.is_affirmative("[Thu 29 Oct 13:44] yes\n\n[write-mode] undo 5")
