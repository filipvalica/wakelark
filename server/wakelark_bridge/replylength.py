"""
Reply length. The app's "Reply length" slider is the user's DEFAULT length for a spoken answer, sent in the
x-prefs header as `length=<id>` and passed on in the "[prefs]" line. Before, the prompt fixed one to three sentences and
about 150 words for everyone. Now each stop has its own rule, written here once and pasted into the prompt, and the
user's own words always win: "give me a ten minute rundown" or "just the short version" beats the setting, and no
stop is a hard cap.

The slowest stop is Podcast (30 to 60 minutes of speech, 4,500 to 9,000 words, about 12,000 tokens). That fits what the
claude CLI will write in one reply (its default output limit is 32,000 tokens), so no output-limit setting is changed; the
bridge's per-turn time limit grows with the stop instead (timeout_factor), because a long reply takes minutes to write.

This file is shared unchanged by the public bridge and the owner's private copy.
"""
from __future__ import annotations

import re

DEFAULT = "brief"

# id -> (label, spoken length, rule). Words are at about 150 a minute. The ids are the app's (settings/ReplyLength.kt) and never change.
STOPS: dict[str, tuple[str, str, str]] = {
    "brief": ("Brief", "a sentence or two",
              "Answer in one to three sentences, about 150 words at most, and offer more rather than giving it unasked. "
              "A list has at most three items; if there is more, say so and offer the rest."),
    "short": ("Short", "about 30 seconds",
              "Answer in about 30 seconds of speech (roughly 75 words). A list request gets the whole list, one short line per item."),
    "medium": ("Medium", "about 2 minutes",
               "Answer in about 2 minutes of speech (roughly 300 words): the answer, the main reasons or steps, one example. A list request gets the whole list."),
    "long": ("Long", "about 5 minutes",
             "Answer in about 5 minutes of speech (roughly 750 words), explained properly, with the context and the details that matter. "
             "A list request gets the whole list, each item explained."),
    "very_long": ("Very long", "about 15 minutes",
                  "Answer in about 15 minutes of speech (roughly 2,200 words): a thorough briefing in parts, with spoken signposts between them "
                  "(\"first\", \"next\", \"to finish\"). A list request gets the whole list, each item covered fully."),
    "podcast": ("Podcast", "30 to 60 minutes",
                "Answer like a solo podcast episode of 30 to 60 minutes of speech (roughly 4,500 to 9,000 words, scaled to how much the topic honestly "
                "holds): an opening that says what the episode covers, clear parts with spoken transitions, concrete examples and stories, and a closing. "
                "Write the whole episode in this one reply and do not stop to ask whether to go on. No filler, no repeating yourself to pad the time."),
}
IDS = tuple(STOPS)

# How many times the bridge's usual per-turn time limit (TURN_TIMEOUT_S, 10 minutes) a stop may take. Writing 9,000 words at
# 40 to 60 tokens a second is 3 to 5 minutes before any tool work, so the longest stop gets four times the limit.
TIMEOUT_FACTOR = {"brief": 1.0, "short": 1.0, "medium": 1.0, "long": 1.5, "very_long": 2.0, "podcast": 4.0}


def clean(value: str | None) -> str:
    v = (value or "").strip().lower()
    return v if v in STOPS else DEFAULT


def from_prefs(prefs_line: str | None) -> str:
    """The stop named in a "[prefs] ... length=<id>" line, else the default."""
    for tok in (prefs_line or "").split():
        if tok.startswith("length="):
            return clean(tok[7:])
    return DEFAULT


def timeout_factor(stop: str | None) -> float:
    """What to multiply the per-turn time limit by: longer stops take minutes to write, and a kill mid-reply loses the whole answer."""
    return TIMEOUT_FACTOR[clean(stop)]


def prompt_rules() -> str:
    """The prompt text for the length setting: one rule per stop, then how the user's words and the setting combine."""
    lines = [
        "- Reply length. A \"[prefs]\" line may carry length=<stop>. That is the user's default length; with no length, use brief. The stops:",
    ]
    for sid, (label, spoken, rule) in STOPS.items():
        lines.append(f"  - length={sid} ({label}, {spoken}): {rule}")
    lines += [
        "  - An explicit request in the user's own words always beats the setting (\"give me a ten minute rundown\", \"just the short version\", "
        "\"one sentence\"). Nothing here is a hard cap: if the answer truly needs more, or they ask for more, give it.",
        "  - A \"[length] This reply only: ...\" line means the bridge read a length for this one reply from the user's words: write this reply "
        "at that length, all of it in this reply, and do not change the setting or mention it.",
        "  - Longer stops are still heard, not read: plain spoken sentences, no markdown, a list is spoken as a sequence (\"first, ... second, ...\"). "
        "Lead with the answer; never pad.",
        "  - To change the setting when they ask (\"make replies longer\", \"set reply length to medium\") and the phone did not catch it, reply with "
        "\"[[do: set reply length to <stop>]]\" (brief, short, medium, long, very long or podcast) and nothing before it.",
    ]
    return "\n".join(lines)


# -- one reply's length from the user's own words --
"""
"Podcast length", "a 30 minute rundown", "extended length", "speak as long as you can": a length for THIS reply only.
The slider stays as it is; the next turn is back to it. Mapped here, not left to the model, which gave
"extended length" and "speak as long as you can" with the slider at medium 174 and 592 words for a
5,500-word script. A number of minutes counts only next to a talk word (rundown, briefing, version, episode ...) or
after "talk/speak/go on ... for", so "set a timer for 30 minutes" is never a length.
"""
_NUM_WORDS = {"one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
              "fifteen": 15, "twenty": 20, "thirty": 30, "forty": 40, "forty five": 45, "fifty": 50, "sixty": 60, "a": 1, "an": 1}
_TALK = r"(?:rundown|run down|briefing|brief|summary|overview|version|explanation|episode|podcast|talk|update|recap|review|lecture|deep dive|story|answer|reply)"
_N = r"(\d+|half a|" + "|".join(sorted((re.escape(k) for k in _NUM_WORDS), key=len, reverse=True)) + r")"
_MINUTES_BEFORE = re.compile(r"\b" + _N + r"[ -](?:minute|min)s?(?: long)? " + _TALK + r"\b")
_HOUR_BEFORE = re.compile(r"\b(?:an?|one)[ -]hour(?: long)? " + _TALK + r"\b|\bhalf[ -]hour(?: long)? " + _TALK + r"\b")
_FOR_MINUTES = re.compile(r"\b(?:talk|speak|go on|keep going|explain|tell me|walk me through)\b[^.?!]{0,80}? for (?:about |around )?" + _N + r" (?:minute|min)s?\b")
_PHRASES = [
    (re.compile(r"\b(?:podcast (?:length|style|version|episode|format)|as a podcast|like a podcast|speak as long as you can|"
                r"talk as long as you can|as long as you can|(?:don'?t|do not) stop (?:talking|speaking)|the whole (?:script|episode)|full length|extended (?:length|version))\b"), "podcast"),
    (re.compile(r"\b(?:extended (?:answer|reply)|in great detail|very long (?:version|answer|reply))\b"), "very_long"),
    (re.compile(r"\b(?:long version|long answer|in depth|in detail|deep dive|explain (?:it )?properly)\b"), "long"),
    (re.compile(r"\b(?:medium length|a couple of minutes)\b"), "medium"),
    (re.compile(r"\b(?:short version|quick version|in thirty seconds|in 30 seconds)\b"), "short"),
    (re.compile(r"\b(?:in (?:one|a) sentence|in a few words|just the gist|briefly|keep it short|tl ?dr)\b"), "brief"),
]


def _minutes_to_stop(m: float) -> str:
    if m < 1:
        return "short"
    if m <= 3:
        return "medium"
    if m <= 8:
        return "long"
    if m <= 22:
        return "very_long"
    return "podcast"


def _num(tok: str) -> float:
    return 0.5 if tok == "half a" else float(tok) if tok.isdigit() else float(_NUM_WORDS[tok])


def from_words(text: str | None) -> str | None:
    """The stop the user's words ask for in this turn, or None when they name no length."""
    t = re.sub(r"\s+", " ", (text or "").lower().replace("\u2019", "'")).strip()
    if not t:
        return None
    if _HOUR_BEFORE.search(t):  # half an hour or an hour: both are podcast length
        return "podcast"
    for rx in (_MINUTES_BEFORE, _FOR_MINUTES):
        m = rx.search(t)
        if m:
            return _minutes_to_stop(_num(m.group(1)))
    for rx, stop in _PHRASES:
        if rx.search(t):
            return stop
    return None


def override_prefs(prefs_line: str | None, stop: str) -> str:
    """The "[prefs]" line with length=<stop> for this turn, and a note that the setting itself is unchanged."""
    toks = [tok for tok in (prefs_line or "[prefs]").split() if not tok.startswith("length=")]
    if not toks or toks[0] != "[prefs]":
        toks = ["[prefs]"] + toks
    label, spoken, _ = STOPS[stop]
    return " ".join(toks + [f"length={stop}"]) + f"\n[length] This reply only: {label} ({spoken}), because the user asked for it. Their setting is unchanged."
