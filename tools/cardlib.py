#!/usr/bin/env python3
"""
Test-card model shared by the rigs (tools/emu_card.py, tools/desk_loop.py).

A card is a YAML file, tools/cards/<version>.yaml:

  card: v54
  title: v54 test card
  before: "install v54 and ..."          # the "Before you start" sentence of the human card
  steps:
    - id: weather-here                    # unique, stable; reports and marks use it
      who: rig | person                   # rig = a machine runs it; person = needs a car, earbuds out of the house or a store
      rigs: [emu, desk]                   # which rigs can run a rig step (default both)
      title: Weather for where you are
      say: "what's the weather"           # what is said (a string, or a list for follow-ups said in turn); desk loop: {clock+3} is the time 3 minutes on ("4:07 pm"),
                                          #   {snapshot:regex} the last number in a kept item ("Speech speed, 1.3x" gives 1.3)
      wake: yes | no | PATH.wav           # yes (default): wake first; no: the conversation is already open; a path: that clip is the wake
      stt: ok | error5 | empty            # emulator recognizer stand-in for this step (default ok)
      bridge: stub | real                 # who answers (default stub); a real-only step is skipped when the rig runs the stub
      stub_reply: "Okay. [[do: volume up]]"   # emulator + stub only: the reply to this step's words
      hooks: [{cmd: open, name: settings}]    # emulator test hooks run before the words (DebugHooks)
      screen:                             # desk loop only: phone screen actions over adb, after the words (or alone, with no say)
        - open: .settings.SettingsActivity  #   start one of the app's screens (name relative to the package)
        - tap: "regex"                    #   tap the first on-screen item whose text, description, resource id or class matches
        - drag: {match: "regex", to: 0.8} #   drag across that item from its centre to this share of its width (a slider)
        - key: BACK                       #   a key event (BACK, HOME, ENTER, MOVE_END, DEL, ...); CTRL_LEFT+MOVE_END presses them together
        - snapshot: "regex"               #   keep that item's text for the run: `expect.unchanged` and {snapshot:regex} in say read it back
        - type: "words"                   #   type into the field that has focus (tap it first)
        - wait: 2                         #   seconds
        - wait_log: "regex"               #   until the phone logs a matching line, up to the step's timeout (an action that waits on the app)
        - get: /v1/viewer                 #   GET from the bridge; the reply joins the screen text the checks read
        - shell: "settings get secure ..."  #   an adb shell command ({snapshot:regex} works here too); its output joins the screen text the checks read
        - post: {path: /v1/alerts/post, body: {text: "rig {run}: ..."}}  #   POST JSON to the bridge ({run} becomes the run name)
      expect:
        log: ["regex", ...]               # each must match a log line of the step's window ("Tag: message")
        absent: ["regex"]                 # none may match
        result: {kind: volume, ok: true}  # exactly one `Directive: result kind=.. ok=..` line, with these values
        said: "regex"                     # the said="..." of that result line; a list checks each result line in turn (v0.75: one per [[do:]])
        spoken: "regex"                   # desk loop only: the reply the app sent to its voice, read from the phone log in test mode
        results: 1                        # how many result lines are expected (default 1)
        clock: true                       # desk loop only: the time said must match the clock within 3 minutes
        screen: ["regex"]                 # desk loop only: each must match the text on the phone screen after the screen actions
        screen_absent: ["regex"]          # desk loop only: none may match that text
        activity: "regex"                 # desk loop only: the app screen in front then (e.g. ModelViewerActivity)
        unchanged: "regex"                # desk loop only: that item's text is exactly what an earlier snapshot kept (a setting put back)
        one_turn: true                    # desk loop only: the whole say reached the phone as ONE recognizer result (a long answer with [pause 1.5] in it, t176)
      timeout: 20                         # seconds for the window
      barge: 4                            # desk loop only: play the wake phrase this many seconds into the spoken reply (interrupting it)
      barge_say: "stop"                   # desk loop only: say this line at the barge point instead of the wake phrase
      barge_wake: true                    # desk loop only: with barge_say, play the wake phrase first and say the line once the phone listens (talk-over off)
      barge_thinking: 2                   # desk loop only: play the wake phrase this many seconds after the phone's STT result, before the reply starts
      grade: false                        # desk loop only: leave this reply out of the answer grader, when the step measures behaviour and not the words
      front: true                         # desk loop only: bring the app to the front first (an earlier step may have left Maps open)
      fails_on: [v53]                     # desk loop only: builds this step is KNOWN to fail on; a replay on that build counts it as caught when it fails
      human: "Do X. Expect Y."            # who: person only: the line on the card the tester reads (start "Parked:" in it if it is)
      note: "why a machine cannot do it" # free text for the rig card
      area: alarms                        # test_plan.py: the feature, for choosing nearby regression tests
      group: alarm-round                  # test_plan.py: tests that only make sense run together
      random: false                       # test_plan.py: never a random pick (a tabled test)

Lines of a log window are normalised to "Tag: message" whether they come from `adb logcat -v threadtime`
or from the phone's diagnostic log, so one regex serves both rigs. A step with screen checks always keeps a screenshot and the
screen text (uiautomator) as evidence, pass or fail, so a person can look at what a regex cannot judge. Standard library plus PyYAML.
"""
from __future__ import annotations

import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

MAX_PERSON_STEPS = 5
WHO = ("rig", "person")
RIGS = ("emu", "desk")
THREADTIME = re.compile(r"^\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+[VDIWEF]\s+(\S+?)\s*:\s?(.*)$")
DIAG = re.compile(r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)? [VDIWEF] \[([^\]]+)\] (.*)$")
SPOKEN_MISMATCH = "the app said "
NO_TIME = "no time of day"
RESULT = re.compile(r'Directive: *result kind=([A-Za-z0-9_.-]+) ok=(true|false) said="(.*?)"?\s*$')


def normalise(line: str) -> str | None:
    """'Tag: message' for a logcat threadtime line or a phone-diag line, else None."""
    for pat in (THREADTIME, DIAG):
        m = pat.match(line.rstrip("\n"))
        if m:
            return f"{m.group(1)}: {m.group(2)}"
    return None


def normalise_all(lines) -> list[str]:
    return [n for n in (normalise(l) for l in lines) if n is not None]


@dataclass
class Step:
    id: str
    who: str = "rig"
    rigs: list = field(default_factory=lambda: list(RIGS))
    title: str = ""
    say: list = field(default_factory=list)
    wake: str = "yes"
    stt: str = "ok"
    bridge: str = "stub"
    stub_reply: str | None = None
    hooks: list = field(default_factory=list)
    screen: list = field(default_factory=list)
    expect: dict = field(default_factory=dict)
    timeout: float = 20.0
    barge: float = 0.0
    barge_say: str = ""
    barge_wake: bool = False
    barge_thinking: float = 0.0
    front: bool = False
    grade: bool = True
    fails_on: list = field(default_factory=list)
    human: str = ""
    note: str = ""
    group: str = ""

    @property
    def parked(self) -> bool:
        return self.human.lower().startswith("parked")


@dataclass
class Card:
    card: str
    title: str
    before: str
    steps: list

    def by_who(self, who: str) -> list:
        return [s for s in self.steps if s.who == who]


def _as_list(v) -> list:
    return [] if v is None else v if isinstance(v, list) else [v]


def parse_card(data: dict) -> Card:
    steps = []
    for raw in data.get("steps") or []:
        s = Step(id=str(raw.get("id", "")))
        s.who = raw.get("who", "rig")
        s.rigs = list(raw.get("rigs") or RIGS)
        s.title = raw.get("title", "")
        s.say = [str(x) for x in _as_list(raw.get("say"))]
        w = raw.get("wake", "yes")
        w = {True: "yes", False: "no"}.get(w, w) if isinstance(w, bool) else str(w)
        s.wake = w.lower() if w.lower() in ("yes", "no") else w
        s.stt = raw.get("stt", "ok")
        s.bridge = raw.get("bridge", "stub")
        s.stub_reply = raw.get("stub_reply")
        s.hooks = _as_list(raw.get("hooks"))
        s.screen = _as_list(raw.get("screen"))
        s.expect = raw.get("expect") or {}
        s.timeout = float(raw.get("timeout", 20))
        try:
            s.barge = float(raw.get("barge") or 0)
        except (TypeError, ValueError):
            s.barge = -1.0
        s.barge_say = str(raw.get("barge_say") or "")
        s.barge_wake = bool(raw.get("barge_wake"))
        try:
            s.barge_thinking = float(raw.get("barge_thinking") or 0)
        except (TypeError, ValueError):
            s.barge_thinking = -1.0
        s.front = bool(raw.get("front"))
        s.grade = raw.get("grade", True) is not False
        s.fails_on = [str(x) for x in _as_list(raw.get("fails_on"))]
        s.human = (raw.get("human") or "").strip()
        s.note = raw.get("note", "") or ""
        s.group = str(raw.get("group") or "")
        steps.append(s)
    return Card(card=str(data.get("card", "")), title=data.get("title") or f"{data.get('card', '')} test card",
                before=(data.get("before") or "").strip(), steps=steps)


def load_card(path) -> Card:
    import yaml  # PyYAML; the workspace venv has it
    try:
        data = yaml.safe_load(Path(path).read_text())
    except yaml.YAMLError as e:
        raise SystemExit(f"card error: {path} is not valid YAML: {str(e).splitlines()[0] if str(e) else e}") from e
    return parse_card(data or {})


def validate(card: Card) -> list[str]:
    """Every problem with a card, as sentences. Empty means it can ship."""
    errs: list[str] = []
    if not re.fullmatch(r"v\d+[\w.-]*", card.card):
        errs.append(f"card id '{card.card}' should look like v54 (the bridge uses the file name as the card title)")
    seen: set[str] = set()
    for s in card.steps:
        where = f"step '{s.id or '?'}'"
        if not s.id or not re.fullmatch(r"[a-z0-9][a-z0-9-]*", s.id):
            errs.append(f"{where}: id must be lower-case words with hyphens")
        if s.id in seen:
            errs.append(f"{where}: duplicate id")
        seen.add(s.id)
        if s.who not in WHO:
            errs.append(f"{where}: who must be rig or person")
        if any(r not in RIGS for r in s.rigs):
            errs.append(f"{where}: rigs must be from {list(RIGS)}")
        if s.stt not in ("ok", "error5", "empty"):
            errs.append(f"{where}: stt must be ok, error5 or empty")
        if s.bridge not in ("stub", "real"):
            errs.append(f"{where}: bridge must be stub or real")
        if s.who == "person":
            if not s.human:
                errs.append(f"{where}: a step for a person needs a human line ('Do X. Expect Y.')")
            if "\u2014" in s.human:
                errs.append(f"{where}: no em dashes in the human line")
        else:
            if s.who == "rig" and not s.expect:
                errs.append(f"{where}: a rig step needs an expect block")
            if s.who == "rig" and not s.say and not s.hooks and not s.screen:
                errs.append(f"{where}: a rig step needs words to say, a hook to run or screen actions")
        for key in ("log", "absent"):
            for rx in _as_list(s.expect.get(key)):
                try:
                    re.compile(rx)
                except re.error as e:
                    errs.append(f"{where}: bad regex in expect.{key}: {e}")
        for key in ("said", "spoken"):
            for rx in _as_list(s.expect.get(key)):
                try:
                    re.compile(rx)
                except re.error as e:
                    errs.append(f"{where}: bad regex in expect.{key}: {e}")
        errs += [f"{where}: {e}" for e in screen_errors(s)]
        if s.barge < 0:
            errs.append(f"{where}: barge must be a number of seconds")
        if s.barge_thinking < 0 or (s.barge_thinking and s.barge):
            errs.append(f"{where}: barge_thinking must be a number of seconds, and not with barge")
        if s.stub_reply and s.bridge == "real":
            errs.append(f"{where}: stub_reply makes no sense with bridge: real")
    n = len(card.by_who("person"))
    if n > MAX_PERSON_STEPS:
        errs.append(f"{n} steps are marked who: person; the human card has room for {MAX_PERSON_STEPS}. Move the rest to the rig or cut them")
    return errs


SCREEN_ACTIONS = ("open", "tap", "drag", "key", "wait", "wait_log", "post", "shell", "get", "type", "snapshot", "host")
SCREEN_EXPECT = ("screen", "screen_absent", "activity", "unchanged")


def uses_screen(step: Step) -> bool:
    return bool(step.screen) or any(k in step.expect for k in SCREEN_EXPECT)


def deletes_text(step: Step) -> bool:
    """A step that deletes characters on the phone (DEL keys): safe only when the round's earlier steps added what it deletes."""
    return any(isinstance(a, dict) and re.search(r"\bDEL\b", str(a.get("key", ""))) for a in step.screen)


def screen_errors(s: Step) -> list[str]:
    """What is wrong with a step's screen actions and screen checks. Only the desk loop has the phone's screen."""
    errs = []
    if uses_screen(s) and s.rigs != ["desk"]:
        errs.append("screen actions and checks run on the desk rig only: set rigs: [desk]")
    rxs = [x for k in SCREEN_EXPECT for x in _as_list(s.expect.get(k))]
    for a in s.screen:
        if not isinstance(a, dict) or len(a) != 1 or next(iter(a)) not in SCREEN_ACTIONS:
            errs.append(f"each screen action is one of {list(SCREEN_ACTIONS)}, got {a!r}")
            continue
        (k, v), = a.items()
        if k in ("tap", "wait_log", "snapshot"):
            rxs.append(v)
        elif k == "drag":
            if not isinstance(v, dict) or "match" not in v or not 0 <= float(v.get("to", -1)) <= 1:
                errs.append("drag needs {match: regex, to: 0..1} (not on, which YAML reads as true)")
            else:
                rxs.append(v["match"])
        elif k == "post" and not (isinstance(v, dict) and str(v.get("path", "")).startswith("/") and isinstance(v.get("body", {}), dict)):
            errs.append("post needs {path: /v1/..., body: {...}}")
        elif k == "type" and not re.fullmatch(r"[\w .,=-]+", str(v)):
            errs.append("type takes plain words (letters, digits, spaces, . , = -)")
        elif k == "get" and not str(v).startswith("/"):
            errs.append("get takes a bridge path, /v1/...")
        elif k == "shell" and not (isinstance(v, str) and v.strip()):
            errs.append("shell takes a command")
        elif k == "wait" and not isinstance(v, (int, float)):
            errs.append("wait is a number of seconds")
        elif k in ("open", "key") and not re.fullmatch(r"[\w.$]+(\+[\w.$]+)*", str(v)):
            errs.append(f"{k} takes a name, got {v!r}")
    for rx in rxs:
        try:
            re.compile(str(rx))
        except re.error as e:
            errs.append(f"bad regex in screen: {e}")
    return errs


def ui_nodes(xml: str) -> list[dict]:
    """The items of a `uiautomator dump`, in screen order: text, desc, id, cls and bounds (x1, y1, x2, y2). Empty when it is not a dump."""
    import xml.etree.ElementTree as ET
    try:
        root = ET.fromstring(xml[xml.find("<"):] if "<" in xml else xml)
    except ET.ParseError:
        return []
    out = []
    for n in root.iter("node"):
        b = [int(x) for x in re.findall(r"-?\d+", n.get("bounds", ""))]
        out.append({"text": n.get("text", ""), "desc": n.get("content-desc", ""), "id": n.get("resource-id", ""),
                    "cls": n.get("class", ""), "bounds": tuple(b) if len(b) == 4 else None})
    return out


def find_node(nodes: list[dict], rx: str) -> dict | None:
    """The first item with bounds whose text, description, resource id or class matches (case-insensitive); text matches win."""
    pat = re.compile(rx, re.I)
    for fields in (("text", "desc"), ("id", "cls")):
        for n in nodes:
            if n["bounds"] and any(n[f] and pat.search(n[f]) for f in fields):
                return n
    return None


def screen_text(nodes: list[dict]) -> str:
    """What the screen says, one item per line (text, else description), for the screen checks."""
    return "\n".join(n["text"] or n["desc"] for n in nodes if n["text"] or n["desc"])


def check_screen(expect: dict, text: str, activity: str) -> list[str]:
    """Failures of a step's screen checks against the screen text and the app screen in front. Pure. `unchanged` needs the run's
    snapshots, so desk_loop.run_screen judges it."""
    fails = [f"nothing on the screen matches /{rx}/" for rx in _as_list(expect.get("screen")) if not re.search(rx, text, re.I | re.M)]
    for rx in _as_list(expect.get("screen_absent")):
        m = re.search(rx, text, re.I | re.M)
        if m:
            fails.append(f"the screen shows /{rx}/ but must not: {m.group(0)[:80]!r}")
    if "activity" in expect and not re.search(str(expect["activity"]), activity or ""):
        fails.append(f"screen in front is {activity or 'unknown'!r}, wanted /{expect['activity']}/")
    return fails


def desk_skip_reason(step: Step) -> str | None:
    """Why the desk rig (tools/desk_loop.py) cannot run a step, else None. The emulator plan's desk column uses it too."""
    if step.who != "rig":
        return "needs a person (" + (step.note or "car, earbuds or a store") + ")"
    if "desk" not in step.rigs:
        return "not for the desk rig"
    if step.hooks:
        return "uses emulator test hooks"
    if step.stt != "ok":
        return "needs the emulator's recognizer stand-in"
    if step.stub_reply:
        return "needs the emulator's stub bridge reply"
    if not step.say and not step.screen:
        return "nothing to say and no screen actions"
    return None


@dataclass
class Verdict:
    ok: bool
    failures: list = field(default_factory=list)
    result_kind: str | None = None
    result_ok: bool | None = None
    said: str | None = None
    checked: list = field(default_factory=list)  # what was checked, for the report


def evaluate(step: Step, lines: list[str], reply: str | None = None) -> Verdict:
    """
    Judge one step from the "Tag: message" lines of its window (use normalise_all first) and, on the desk rig, the
    reply the app sent to its voice. Pure. `spoken` is judged only when a reply is given; otherwise it is
    noted as unchecked, never passed silently.
    """
    e = step.expect
    v = Verdict(ok=True)

    def fail(msg: str) -> None:
        v.ok = False
        v.failures.append(msg)

    results = [m for m in (RESULT.search(l) for l in lines) if m]
    if results:
        v.result_kind, v.result_ok, v.said = results[0].group(1), results[0].group(2) == "true", results[0].group(3)
    want = e.get("result")
    if want is not None:
        v.checked.append("result")
        n = e.get("results", 1)
        if len(results) != n:
            fail(f"expected {n} result line(s), saw {len(results)}")
        elif want.get("kind") and not re.fullmatch(str(want["kind"]), v.result_kind or ""):
            fail(f"result kind {v.result_kind!r}, wanted {want['kind']!r}")
        if results and "ok" in want and v.result_ok != bool(want["ok"]):
            fail(f"result ok={str(v.result_ok).lower()}, wanted {str(bool(want['ok'])).lower()}")
    if "said" in e:
        v.checked.append("said")
        for i, rx in enumerate(_as_list(e["said"])):
            got = results[i].group(3) if i < len(results) else None
            if got is None or not re.search(rx, got, re.I):
                fail(f"said={got!r} does not match /{rx}/" + (f" (result line {i + 1})" if i else ""))
    for rx in _as_list(e.get("log")):
        v.checked.append(f"log:{rx}")
        if not any(re.search(rx, l) for l in lines):
            fail(f"no log line matches /{rx}/")
    for rx in _as_list(e.get("absent")):
        v.checked.append(f"absent:{rx}")
        hit = next((l for l in lines if re.search(rx, l)), None)
        if hit:
            fail(f"a log line matches /{rx}/ but must not: {hit[:120]}")
    if "spoken" in e:
        if reply is None:
            v.checked.append("spoken:not-checked")
        else:
            v.checked.append("spoken")
            if not re.search(e["spoken"], reply, re.I):
                fail(f"{SPOKEN_MISMATCH}{reply!r}, which does not match /{e['spoken']}/")
    return v


def main(argv=None) -> int:
    import argparse
    ap = argparse.ArgumentParser(description="Validate a test card YAML.")
    ap.add_argument("card")
    a = ap.parse_args(argv)
    card = load_card(a.card)
    errs = validate(card)
    for e in errs:
        print("card error:", e)
    print(f"{card.card}: {len(card.steps)} steps ({len(card.by_who('person'))} for a person, {len(card.by_who('rig'))} for the rigs)")
    return 1 if errs else 0


if __name__ == "__main__":
    sys.exit(main())
