"""
Skills by voice: "skill, my coach, how do I start" and "use the take a note skill, buy milk".

The server resolves the spoken name, not the phone, so it works with whatever skills the
person has installed. Everything here is pure or reads only skill folders; the bridge decides
what to do with the result.

  parse_trigger(text)           -> (spoken_name, message, split_known) or None
  list_skills(roots)            -> [Skill]   user-invocable skills and commands found on disk
  resolve(spoken, skills)       -> Match     one of: exact / confirm / ask / none, with candidates
  resolve_choice(answer, names) -> 0, 1 or None   the answer to "Did you mean A or B?"

Matching is deterministic: names are compared with spaces, hyphens and case removed, so "my coach"
is `mycoach` and "take a note" is `takeanote`. A spoken name that is only a part of a skill name
("coach") or a close mishearing ("my coat") scores lower; two near-equal candidates are asked
about, never guessed. Only a match that is exact once spaces and case are gone, or scores
CONFIDENT or better, runs without a question; any weaker single match is confirmed first
("Did you mean my contractor?"), because a mishearing must not run the wrong skill.
"""
import difflib
import json
import re
from dataclasses import dataclass
from pathlib import Path

EXACT = 0.999      # compact forms equal
MIN_SCORE = 0.62   # below this a candidate is not offered as a match
CONFIDENT = 0.9    # at or above this a single match runs directly; below it the user confirms first
FUZZY_CAP = 0.89   # similarity and part-of-a-name scores stay under CONFIDENT: only equal names and "my" drops run unasked
ASK_GAP = 0.08     # a second candidate this close to the first is asked about
FRONT_MATTER = re.compile(r"\A---\s*\n(.*?)\n---\s*(?:\n|\Z)", re.S)
FILLER_WORDS = {"the", "a", "an", "please", "my"}  # dropped only for the "without my" second form
MAX_NAME_WORDS = 4
MODEL_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:\[\]-]{0,63}")
BACK_TO_NORMAL = re.compile(r"(?:ok(?:ay)?\s+)?(?:go\s+|get\s+)?back\s+to\s+normal(?:\s+mode)?(?:\s+please)?")


@dataclass(frozen=True)
class Skill:
    name: str          # what goes after the slash, e.g. "mycoach" or "plugin:skill"
    description: str = ""
    path: str = ""
    model: str = ""    # the skill's own frontmatter `model:`, "" when it has none (or says inherit)


@dataclass
class Match:
    kind: str                      # "exact" | "confirm" | "ask" | "none"
    skill: Skill | None = None     # exact, confirm
    candidates: list[Skill] | None = None  # ask: two; none: up to three closest


# ---------------------------------------------------------------- the spoken trigger

SKILL_FIRST = re.compile(r"^\s*(?:hey\s+)?skill\b[\s,:.;-]*(?P<rest>.+)$", re.I | re.S)
USE_SKILL = re.compile(r"^\s*(?:please\s+)?use\s+(?:the\s+)?(?P<name>.+?)\s+skill\b[\s,:.;-]*(?P<msg>.*)$", re.I | re.S)
USE_SKILL_FIRST = re.compile(r"^\s*(?:please\s+)?use\s+(?:the\s+)?skill\s+(?P<rest>.+)$", re.I | re.S)


def parse_trigger(text: str):
    """
    (spoken_name, message, split_known) or None when the words are not a skill request.
    split_known is True when the speaker's words show where the name ends (a comma, or
    "use the X skill"); False when the name has to be found by trying the first few words.
    With split_known False, `spoken_name` holds the whole rest and `message` is empty.
    """
    t = (text or "").strip()
    m = USE_SKILL.match(t)
    if m and m.group("name").strip().lower() not in ("", "the", "a", "my"):
        return m.group("name").strip(), m.group("msg").strip(), True
    m = USE_SKILL_FIRST.match(t) or SKILL_FIRST.match(t)
    if not m:
        return None
    rest = m.group("rest").strip(" ,:.;-")
    if not rest:
        return None
    if "," in rest:
        name, _, msg = rest.partition(",")
        if name.strip():
            return name.strip(), msg.strip(" ,"), True
    return rest, "", False


# ---------------------------------------------------------------- finding skills

def compact(s: str) -> str:
    """Lower-case letters and digits only: 'My Coach', 'my-coach' and 'mycoach' are one name."""
    return re.sub(r"[^a-z0-9]", "", s.lower())


def _front(path: Path) -> dict[str, str]:
    try:
        head = path.read_text(errors="replace")[:4000]
    except OSError:
        return {}
    m = FRONT_MATTER.match(head)
    out: dict[str, str] = {}
    for line in (m.group(1).splitlines() if m else []):
        k, sep, v = line.partition(":")
        if sep and k.strip() and not line.startswith((" ", "\t")):
            out[k.strip().lower()] = v.strip().strip("'\"")
    return out


def _invocable(meta: dict[str, str]) -> bool:
    return meta.get("user-invocable", "true").lower() not in ("false", "no", "0")


def _scan(root: Path, prefix: str, kind: str) -> list[Skill]:
    """kind 'skills': <root>/<name>/SKILL.md. kind 'commands': <root>/<name>.md."""
    out: list[Skill] = []
    try:
        entries = sorted(root.iterdir())
    except OSError:
        return out
    for e in entries:
        f = e / "SKILL.md" if kind == "skills" else e
        if kind == "skills" and not e.is_dir():
            continue
        if kind == "commands" and (e.suffix != ".md" or not e.is_file()):
            continue
        if not f.is_file():
            continue
        meta = _front(f)
        if not _invocable(meta):
            continue
        name = (meta.get("name") if kind == "skills" else None) or (e.name if kind == "skills" else e.stem)
        name = name.strip()
        if re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", name):
            model = meta.get("model", "")
            model = model if MODEL_NAME.fullmatch(model) and model.lower() != "inherit" else ""
            out.append(Skill(prefix + name, meta.get("description", "")[:200], str(f), model))
    return out


def plugin_roots(claude_home: Path) -> list[Path]:
    """Install folders of the plugins Claude Code lists, best effort (the file's layout is Claude Code's)."""
    try:
        data = json.loads((claude_home / "plugins" / "installed_plugins.json").read_text())
        plugins = data.get("plugins", {}) if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return []
    try:  # a plugin Claude Code has switched off must not show here either
        on = json.loads((claude_home / "settings.json").read_text()).get("enabledPlugins", {})
    except (OSError, ValueError, AttributeError):
        on = {}
    out = []
    for key, entries in plugins.items():
        if on.get(key) is not True:
            continue
        for ent in entries if isinstance(entries, list) else []:
            p = ent.get("installPath") if isinstance(ent, dict) else None
            if isinstance(p, str):
                out.append(Path(p))
    return out


def list_skills(workdir: Path | None, claude_home: Path | None = None, extra_dirs=(), plugins: bool = True) -> list[Skill]:
    """
    Every user-invocable skill, first hit wins on a name: the working folder's own, then the user's
    (~/.claude), then any extra folders, then plugins as `plugin:skill`. Slash commands
    (`commands/<name>.md`) count too, because a skill can be a command file.
    """
    home = claude_home if claude_home is not None else Path.home() / ".claude"
    found: list[Skill] = []
    bases = ([Path(workdir) / ".claude"] if workdir else []) + [home] + [Path(d) for d in extra_dirs]
    for b in bases:
        found += _scan(b / "skills", "", "skills") + _scan(b / "commands", "", "commands")
    if plugins:
        for root in plugin_roots(home):
            pname = root.parent.name if re.fullmatch(r"\d[\w.+-]*", root.name) else root.name
            found += _scan(root / "skills", pname + ":", "skills") + _scan(root / "commands", pname + ":", "commands")
    seen, out = set(), []
    for s in found:
        if s.name not in seen:
            seen.add(s.name)
            out.append(s)
    return out


# ---------------------------------------------------------------- matching

def score(spoken: str, skill_name: str) -> float:
    """
    0..1 for how well the spoken words name this skill. 1.0 means equal once spaces, hyphens and
    case are gone. A plugin skill ("pm:roadmap") is also matched on the part after the colon, a
    little lower. A spoken name inside the skill's name ("coach" in "mycoach"), or the skill's
    name inside the spoken words, scores by how much of the longer one it covers; anything else
    falls back to string similarity, which carries mishearings.
    """
    s = compact(spoken)
    if not s:
        return 0.0
    best = 0.0
    names = [(skill_name, 1.0)]
    if ":" in skill_name:
        names.append((skill_name.split(":", 1)[1], 0.97))
    for nm, cap in names:
        c = compact(nm)
        if not c:
            continue
        if s == c:
            v = 1.0
        else:
            v = difflib.SequenceMatcher(None, s, c).ratio()
            short, long_ = sorted((s, c), key=len)
            if len(short) >= 3 and short in long_:
                v = max(v, 0.55 + 0.4 * len(short) / len(long_))
            v = min(v, FUZZY_CAP)
            # Dropping a leading "my" on either side: "coach" for mycoach, "my notes" for notes.
            for a, b in ((s, c), (c, s)):
                if a.startswith("my") and a[2:] == b:
                    v = max(v, 0.95)
        best = max(best, min(v, 1.0) * cap)
    return best


def _ranked(spoken: str, skills: list[Skill]) -> list[tuple[float, Skill]]:
    return sorted(((score(spoken, s.name), s) for s in skills), key=lambda t: (-t[0], t[1].name))


def resolve(spoken: str, skills: list[Skill]) -> Match:
    """
    exact: one skill clearly meant. confirm: one likely skill, below CONFIDENT, to be confirmed. ask: the two best are too close to call. none: nothing good;
    `candidates` holds the three closest by score (empty when no skills are installed).
    """
    return _match_from(_ranked(spoken, skills))


def _match_from(ranked: list) -> Match:
    if not ranked:
        return Match("none", candidates=[])
    top_s, top = ranked[0]
    if top_s < MIN_SCORE:
        return Match("none", candidates=[s for _, s in ranked[:3]])
    if top_s >= EXACT:
        return Match("exact", skill=top)
    if len(ranked) > 1 and top_s - ranked[1][0] < ASK_GAP and ranked[1][0] >= MIN_SCORE:
        return Match("ask", candidates=[top, ranked[1][1]])
    if top_s < CONFIDENT:
        return Match("confirm", skill=top)
    return Match("exact", skill=top)


def split_and_resolve(rest: str, skills: list[Skill]) -> tuple[Match, str]:
    """
    For a request with no comma ("my coach how do I start"): try the first 1..4 words as the
    name. Prefer an exact equal; otherwise the longest prefix that resolves with a good score
    (longer wins a tie, since "take a note" must not stop at "take"). Returns the Match and the
    message that follows the chosen words. When nothing resolves, the match is the "none" for
    the first two words.
    """
    words = rest.split()
    best = None  # (rank tuple, match, n)
    for n in range(1, min(MAX_NAME_WORDS, len(words)) + 1):
        spoken = " ".join(words[:n])
        ranked = _ranked(spoken, skills)
        if not ranked:
            break
        sc = ranked[0][0]
        m = _match_from(ranked)
        # A whole-name equality beats a fuzzy hit; among equals the longer prefix wins.
        key = (sc >= EXACT, round(sc, 3) if sc < EXACT else 1.0, n)
        if m.kind != "none" and (best is None or key > best[0]):
            best = (key, m, n)
    if best:
        return best[1], " ".join(words[best[2]:])
    n = min(2, len(words))
    return resolve(" ".join(words[:n]), skills), " ".join(words[n:])


FIRST_WORDS, SECOND_WORDS = {"first", "1", "one", "a"}, {"second", "2", "two", "b", "last"}
CHOICE_FILLER = {"the", "please", "i", "mean", "meant", "it", "is", "was", "skill", "number", "yes", "yeah"}


def resolve_choice(answer: str, names: list[str]) -> int | None:
    """Index into the two offered names for the answer to "Did you mean A or B?", or None when unclear."""
    words = [w for w in re.sub(r"[^a-z0-9 ]", " ", (answer or "").lower()).split() if w not in CHOICE_FILLER]
    if len(words) > 1 and words[-1] == "one":
        words = words[:-1]  # "the first one"
    if not words:
        return None
    if len(words) == 1 and words[0] in FIRST_WORDS:
        return 0
    if len(words) == 1 and words[0] in SECOND_WORDS:
        return 1
    scores = [score(" ".join(words), n) for n in names]
    if max(scores) >= MIN_SCORE and abs(scores[0] - scores[1]) >= ASK_GAP:
        return scores.index(max(scores))
    return None


CANCEL_ANSWER = re.compile(r"^\W*(?:no|nope|cancel|never ?mind|forget it|stop|none|neither)\b", re.I)
YES_ANSWER = re.compile(r"^\W*(?:yes|yeah|yep|yup|sure|ok|okay|correct|right|that one|do it|go ahead)\b", re.I)


def is_back_to_normal(text: str) -> bool:
    """Said alone, "back to normal" ends a skill conversation (a profile)."""
    return bool(BACK_TO_NORMAL.fullmatch(" ".join(re.sub(r"[^a-z ]", " ", (text or "").lower()).split())))


def is_cancel(answer: str) -> bool:
    return bool(CANCEL_ANSWER.match(answer or ""))


def is_yes(answer: str) -> bool:
    return bool(YES_ANSWER.match(answer or ""))


def say_name(name: str) -> str:
    """A skill name as it is spoken: 'my-coach' and 'pm:roadmap' read as words."""
    return re.sub(r"\s+", " ", re.sub(r"[-_:.]+", " ", name)).strip()


def ask_text(cands: list[Skill]) -> str:
    return f"Did you mean {say_name(cands[0].name)} or {say_name(cands[1].name)}?"


def confirm_text(cand: Skill) -> str:
    return f"Did you mean {say_name(cand.name)}?"


def reask_text(names: list[str]) -> str:
    if len(names) == 1:
        return "Say yes or cancel."
    return f"Say {say_name(names[0])}, {say_name(names[1])}, or cancel."


def none_text(spoken: str, cands: list[Skill]) -> str:
    if not cands:
        return "I did not find any skills to use."
    names = [say_name(s.name) for s in cands[:3]]
    listed = names[0] if len(names) == 1 else ", ".join(names[:-1]) + " or " + names[-1]
    return f"I did not find a skill called {spoken.strip() or 'that'}. The closest are {listed}."


# ---------------------------------------------------------------- one turn

PENDING_TTL_S = 120


def route_turn(text: str, session_id: str, get_skills, pending: dict, now: float | None = None):
    """
    The whole decision for one utterance, so both bridges share it.

    Returns ("send", "/name message") to send into the session instead of the words, ("reply",
    "spoken text") to answer without a model turn, or None to carry on as usual. `get_skills` is
    called only when the words are a skill request. `pending` holds the "Did you mean A or B?"
    question per session (name pair and the message to send), kept for two minutes; whatever the
    user says next either answers it or drops it, so a stale question never catches a later turn.
    """
    import time as _time
    now = _time.time() if now is None else now
    q = pending.pop(session_id, None)
    if q and now - q["ts"] <= PENDING_TTL_S:
        names = q["names"]
        if is_cancel(text):
            return "reply", "Okay, dropped it."
        if len(names) == 1:
            i = 0 if is_yes(text) else None
        else:
            i = resolve_choice(text, names)
        if i is not None:
            return "send", f"/{names[i]} {q['message']}".strip()
        # Unclear. A short answer ("yes", "um") is asked again once, then the request is dropped and
        # said so; it never reaches the model, which never saw the question. A new skill request or a
        # long sentence is a new turn and goes on below.
        if not parse_trigger(text) and len(text.split()) <= 3:
            if q.get("asked"):
                return "reply", "Okay, I dropped the skill request."
            pending[session_id] = {**q, "asked": 1}
            return "reply", reask_text(names)
    parsed = parse_trigger(text)
    if not parsed:
        return None
    spoken, message, split_known = parsed
    skills = get_skills()
    if split_known:
        m = resolve(spoken, skills)
    else:
        m, message = split_and_resolve(spoken, skills)
        spoken = " ".join(spoken.split()[:2])
    if m.kind == "exact":
        return "send", f"/{m.skill.name} {message}".strip()
    if m.kind == "confirm":
        pending[session_id] = {"names": [m.skill.name], "message": message, "ts": now}
        return "reply", confirm_text(m.skill)
    if m.kind == "ask":
        pending[session_id] = {"names": [c.name for c in m.candidates], "message": message, "ts": now}
        return "reply", ask_text(m.candidates)
    return "reply", none_text(spoken, m.candidates or [])
