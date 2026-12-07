"""
Optional hook: fix known speech-to-text mishears before Claude sees the words.

Phone speech recognition has no custom vocabulary the server controls, so a name it always
gets wrong ("cloud code" for Claude Code) is fixed here from a JSON file the user keeps:

    {"rules": [{"pattern": "\\bcloud code\\b", "replacement": "Claude Code"}]}

Case-insensitive regexes, applied in order. The file is re-read every turn so an edit works
without a restart. Fail-open: a missing or broken file, or a bad rule, means no correction,
never a failed turn. The raw words are logged next to the corrected ones in turns.jsonl, so
new rules can come from real mishears instead of guesses.
"""
import json
import re


def load_rules(path, log=None) -> list[tuple[re.Pattern, str]]:
    rules = []
    try:
        with open(path) as f:
            data = json.load(f)
        for entry in data.get("rules", []) if isinstance(data, dict) else []:
            try:
                rules.append((re.compile(entry["pattern"], re.IGNORECASE), str(entry["replacement"])))
            except (re.error, KeyError, TypeError) as e:
                if log:
                    log(f"corrections: bad rule skipped: {e}")
    except FileNotFoundError:
        pass
    except Exception as e:  # noqa: BLE001 -- fail-open, see module docstring
        if log:
            log(f"corrections: failed to load {path}: {e}")
    return rules


def apply(text: str, rules) -> str:
    for rx, repl in rules:
        try:
            text = rx.sub(repl, text)
        except (re.error, IndexError):
            continue  # a replacement naming a group the pattern lacks
    return text
