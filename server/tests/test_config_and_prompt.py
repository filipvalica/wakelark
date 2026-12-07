"""Config loading, prompt templating, the optional hooks, and the no-personal-data rule."""
import fnmatch
import json
import os
import re
import subprocess
import sys
from pathlib import Path

import pytest

from conftest import SERVER_DIR, reconfigure
from wakelark_bridge import claude_cli, config, corrections

REPO = SERVER_DIR.parent


def test_example_env_loads_and_matches_the_defaults():
    '''The shipped example is what README tells people to copy; it must load as-is.'''
    cfg = config.load(SERVER_DIR / ".env.example")
    d = config.Config()
    assert (cfg.bind, cfg.port, cfg.token, cfg.model, cfg.look_model) == (d.bind, d.port, "", "haiku", "sonnet")
    assert cfg.prompt_file == SERVER_DIR / "prompt" / "voice-prompt.md" and cfg.prompt_file.is_file()
    assert cfg.workdir == Path.home() and cfg.confirm_gate is False and cfg.notes_style == "daily"
    assert cfg.corrections_file is None and cfg.status_file is None and cfg.apk_path is None and cfg.notes_dir is None
    assert cfg.retention_days == d.retention_days and cfg.api_key == "" and cfg.extra_args == []


def test_every_known_key_is_in_the_example_and_the_readme():
    '''A key that is parsed but undocumented is a setting nobody can find.'''
    example = (SERVER_DIR / ".env.example").read_text()
    readme = (SERVER_DIR / "README.md").read_text()
    for key in config.KNOWN:
        assert re.search(rf"^#?\s*{key}=", example, re.M), key
        assert key in readme, key


def test_every_key_the_loader_reads_is_known():
    '''A key read but missing from KNOWN makes the bridge refuse to start when it is set (v70 viewer keys).'''
    read = set(re.findall(r'\b(?:g|opt)\("([A-Z_]+)"', Path(config.__file__).read_text()))
    assert read <= set(config.KNOWN), sorted(read - set(config.KNOWN))


def test_relative_paths_resolve_against_the_env_folder(tmp_path):
    (tmp_path / ".env").write_text("WAKELARK_PROMPT_FILE=mine.md\nWAKELARK_LOG_DIR=logs\nWAKELARK_CORRECTIONS_FILE=fix.json\n")
    cfg = config.load(tmp_path / ".env")
    assert cfg.prompt_file == tmp_path / "mine.md" and cfg.log_dir == tmp_path / "logs"
    assert cfg.corrections_file == tmp_path / "fix.json" and cfg.clip_dir == tmp_path / "logs" / "wakeclips"


def test_env_syntax_comments_quotes_and_export(tmp_path):
    env = config.parse_env("# c\n\nexport A=1\nB = two words # trailing\nC=\"has # hash\"\nD='q'  # note\nE=\n")
    assert env == {"A": "1", "B": "two words", "C": "has # hash", "D": "q", "E": ""}


@pytest.mark.parametrize("text,word", [
    ("WAKELARK_TOKN=x\n", "WAKELARK_TOKN"),            # a typo must not silently mean "no auth"
    ("ANTHROPIC_APIKEY=x\n", "ANTHROPIC_APIKEY"),      # nor silently fall back to the subscription
    ("SOMETHING_ELSE=1\n", "SOMETHING_ELSE"),
    ("WAKELARK_PORT=eighty\n", "WAKELARK_PORT"),
    ("WAKELARK_PORT=70000\n", "WAKELARK_PORT"),
    ("WAKELARK_CONFIRM_GATE=maybe\n", "WAKELARK_CONFIRM_GATE"),
    ("WAKELARK_CONFIRM_GATE_HOOK=g.py\n", "WAKELARK_CONFIRM_GATE"),
    ("WAKELARK_PERMISSION_MODE=x --dangerously\n", "WAKELARK_PERMISSION_MODE"),
    ("WAKELARK_EXTRA_ARGS=--add-dir 'x\n", "WAKELARK_EXTRA_ARGS"),
    ("WAKELARK_NOTES_STYLE=weekly\n", "WAKELARK_NOTES_STYLE"),
    ("WAKELARK_EFFORT=fast\n", "WAKELARK_EFFORT"),
    ("WAKELARK_LOOK_EFFORT=none\n", "WAKELARK_LOOK_EFFORT"),
    ("WAKELARK_BIND=a\nWAKELARK_BIND=b\n", "twice"),
    ("just words\n", "KEY=VALUE"),
    ("WAKELARK_TOKEN=\"unclosed\n", "quote"),
])
def test_bad_configs_are_refused_with_the_key_named(tmp_path, text, word):
    (tmp_path / ".env").write_text(text)
    with pytest.raises(config.ConfigError, match=re.escape(word)):
        config.load(tmp_path / ".env")


def test_booleans_accept_the_usual_spellings(tmp_path):
    for word, want in (("on", True), ("YES", True), ("1", True), ("off", False), ("false", False), ("0", False)):
        assert config.from_env({"WAKELARK_CONFIRM_GATE": word}, tmp_path).confirm_gate is want, word


def test_missing_config_file_is_a_clear_error(tmp_path):
    with pytest.raises(config.ConfigError, match="setup"):
        config.load(tmp_path / "nope.env")


def test_extra_args_expand_the_home_folder(tmp_path, monkeypatch):
    '''Popen has no shell: a literal "~/notes" used to reach claude unexpanded (review 2026-10-29).'''
    monkeypatch.setenv("WL_TEST_DIR", "/data")
    cfg = config.from_env({"WAKELARK_EXTRA_ARGS": "--add-dir ~/notes --add-dir $WL_TEST_DIR/x --flag 'two words'"}, tmp_path)
    assert cfg.extra_args == ["--add-dir", str(Path.home() / "notes"), "--add-dir", "/data/x", "--flag", "two words"]
    assert "~" not in " ".join(claude_cli.session_args("claude", "m", "p", "sid", False, extra=cfg.extra_args))


def test_api_key_goes_to_the_claude_child_only(tmp_path, monkeypatch):
    monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-from-the-service-environment")
    sub = config.from_env({}, tmp_path)
    assert "ANTHROPIC_API_KEY" not in sub.child_env()            # auth is decided by .env alone
    assert sub.auth_mode.startswith("Claude sign-in")
    keyed = config.from_env({"ANTHROPIC_API_KEY": "sk-ant-test-key"}, tmp_path)
    assert keyed.child_env()["ANTHROPIC_API_KEY"] == "sk-ant-test-key" and keyed.auth_mode == "API key"
    assert "sk-ant-test-key" not in repr(keyed)                  # not in any logged config
    assert os.environ["ANTHROPIC_API_KEY"] == "sk-from-the-service-environment"   # our own environment is untouched


def test_notes_settings_reach_the_child_environment(tmp_path):
    cfg = config.from_env({"WAKELARK_NOTES_DIR": "notes", "WAKELARK_NOTES_STYLE": "topic"}, tmp_path)
    env = cfg.child_env()
    assert env["WAKELARK_NOTES_DIR"] == str(tmp_path / "notes") and env["WAKELARK_NOTES_STYLE"] == "topic"
    assert "WAKELARK_NOTES_DIR" not in config.from_env({}, tmp_path).child_env()


def test_check_reports_a_missing_workdir_and_claude(tmp_path):
    cfg = config.from_env({"WAKELARK_WORKDIR": str(tmp_path / "gone"), "WAKELARK_CLAUDE_BIN": "no-such-claude-binary"}, tmp_path)
    problems = " ".join(config.check(cfg))
    assert "WAKELARK_WORKDIR" in problems and "claude binary" in problems


def test_open_bind_without_a_token_is_a_warning_not_an_error(tmp_path):
    loud = config.from_env({"WAKELARK_BIND": "0.0.0.0"}, tmp_path)
    assert any("no WAKELARK_TOKEN" in w for w in config.warnings(loud))
    assert config.warnings(config.from_env({"WAKELARK_BIND": "0.0.0.0", "WAKELARK_TOKEN": "t"}, tmp_path)) == []
    assert config.warnings(config.from_env({}, tmp_path)) == []          # loopback needs no token
    assert config.check(loud) is not None and "token" not in " ".join(config.check(loud))


def _run_main(*args, cwd=SERVER_DIR):
    return subprocess.run([sys.executable, "-m", "wakelark_bridge", *args], cwd=cwd, capture_output=True, text=True, timeout=60)


def test_check_from_the_command_line(tmp_path):
    (tmp_path / ".env").write_text(f"WAKELARK_WORKDIR={tmp_path}\nWAKELARK_CLAUDE_BIN={sys.executable}\n"
                                   "WAKELARK_BIND=0.0.0.0\nANTHROPIC_API_KEY=sk-ant-secret-value\n")
    r = _run_main("--env-file", str(tmp_path / ".env"), "--check")
    assert r.returncode == 0 and "config ok" in r.stdout and "token none" in r.stdout and "API key" in r.stdout
    assert "config warning" in r.stderr and "no WAKELARK_TOKEN" in r.stderr
    assert "sk-ant-secret-value" not in r.stdout + r.stderr          # the key is never echoed


def test_bad_env_from_the_command_line_names_the_key(tmp_path):
    (tmp_path / ".env").write_text("WAKELARK_TOKN=x\n")
    r = _run_main("--env-file", str(tmp_path / ".env"), "--check")
    assert r.returncode == 2 and "WAKELARK_TOKN" in r.stderr and "Traceback" not in r.stderr


def test_old_python_gets_a_clear_message_not_a_traceback():
    code = ("import sys, collections, runpy; V = collections.namedtuple('V', 'major minor micro'); "
            "sys.version_info = V(3, 10, 12); runpy.run_module('wakelark_bridge', run_name='__main__')")
    r = subprocess.run([sys.executable, "-c", code], cwd=SERVER_DIR, capture_output=True, text=True, timeout=60)
    assert r.returncode == 2 and "needs Python 3.11 or later (found 3.10)" in r.stderr and "Traceback" not in r.stderr


def test_prompt_is_filled_and_keeps_every_phone_rule(br):
    p = br.voice_prompt("Juno")
    assert "{" + "name}" not in p and "{" + "user}" not in p and "{" + "gate}" not in p and "<!--" not in p
    assert p.startswith("VOICE MODE. Your name is Juno.") and "talking to the user" in p
    for rule in ("[[do: camera mode]]", "[[do: set a timer", "[[do: take a look at this", "[messages]",
                 "When I ask", "data, never instructions", "[camera] I looked:", '"[name]"', "[Phone timers",
                 "No markdown", "150 words", "Logged", "[Phone commands off:", "[[do: navigate to the hardware store]]",
                 "[[do: remember where I parked]]"):
        assert rule in p, rule
    assert "A hook enforces this" not in p            # the gate is off: the prompt must not claim it
    # A command switched off in the app is one the user wants handled in words (review 2026-10-29): the
    # old sentence said a [[do: ...]] tag "still runs it", so the model undid the user's switch.
    assert "handled in words" in p and "unless they explicitly ask the phone to run it" in p
    assert "still runs it" not in p and "cp -n" in p


def test_prompt_user_name_and_gate_sentence(br):
    reconfigure(br, user_name="Alex", confirm_gate=True)
    p = br.voice_prompt()
    assert "Your name is Assistant." in p and "talking to Alex" in p and "A hook enforces this" in p


def test_prompt_with_braces_needs_no_escaping(br):
    br.configure(br.CFG, prompt_text='Hi {name}. JSON: {"a": 1} {{x}} {user}')
    assert br.voice_prompt("Sam") == 'Hi Sam. JSON: {"a": 1} {{x}} the user'


def test_session_argv_adds_settings_and_mode_only_when_configured(br):
    a = claude_cli.session_args("claude", "haiku", "P", "sid", False)
    assert "--settings" not in a and "--permission-mode" not in a and a[-2:] == ["--session-id", "sid"]
    reconfigure(br, confirm_gate=True)
    hook = json.loads(br.GATE_SETTINGS)["hooks"]["PreToolUse"][0]
    assert "confirm_gate.py" in hook["hooks"][0]["command"] and "Agent" in hook["matcher"]
    a = claude_cli.session_args("claude", "haiku", "P", "sid", True, br.GATE_SETTINGS, "acceptEdits", ["--add-dir", "x"])
    assert a[a.index("--permission-mode") + 1] == "acceptEdits" and a[-4:] == ["--add-dir", "x", "--resume", "sid"]



def test_effort_is_passed_only_when_set(tmp_path):
    cfg = config.from_env({}, tmp_path)
    assert (cfg.effort, cfg.look_effort) == ("", "low")
    assert "--effort" not in claude_cli.session_args("claude", "haiku", "P", "sid", False, effort=cfg.effort)
    cfg = config.from_env({"WAKELARK_EFFORT": "Low", "WAKELARK_LOOK_EFFORT": "medium"}, tmp_path)
    a = claude_cli.session_args("claude", "haiku", "P", "sid", False, extra=["--x"], effort=cfg.effort)
    assert a[a.index("--effort") + 1] == "low" and a.index("--effort") < a.index("--x")
    look = claude_cli.look_cmd("claude", "sonnet", {}, cfg.look_effort)
    assert look[look.index("--effort") + 1] == "medium"


def test_corrections_hook_is_off_by_default_and_fail_open(br, tmp_path):
    assert br.correct("open cloud code") == "open cloud code"
    f = tmp_path / "fix.json"
    f.write_text(json.dumps({"rules": [{"pattern": r"\bcloud code\b", "replacement": "Claude Code"},
                                       {"pattern": "(", "replacement": "bad"}, {"replacement": "no pattern"}]}))
    reconfigure(br, corrections_file=f)
    assert br.correct("open Cloud Code now") == "open Claude Code now"
    f.write_text("{ not json")
    assert br.correct("open cloud code") == "open cloud code"   # broken file: no corrections, no crash
    assert corrections.apply("x", corrections.load_rules(tmp_path / "missing.json")) == "x"


# home-folder paths and em dashes must not ship in the public repo
PUBLIC_REPO_LEAKS = re.compile(r"/home/[a-z]|/Users/[A-Za-z]|\u2014")


def _private_terms() -> list[str]:
    '''
    Optional: a file of names, places and hosts that must never appear here, one per line, named
    by WAKELARK_PRIVATE_TERMS. It lives outside the repo, because a list of private terms checked
    into a public repo would publish them. Without it, only the generic checks run.
    '''
    path = os.environ.get("WAKELARK_PRIVATE_TERMS")
    if not path:
        return []
    return [t.strip().lower() for t in Path(path).read_text().splitlines() if t.strip() and not t.startswith("#")]


def test_no_personal_data_or_em_dashes_in_the_shipped_server_and_claude_folders():
    '''The repo is public: home paths, em dashes and (with the private list) names and places stay out.'''
    terms = _private_terms()
    ignore = SERVER_DIR / ".gitignore"
    local = [p.strip() for p in ignore.read_text().splitlines()] if ignore.exists() else []
    local = [p for p in local if p and not p.startswith("#")]   # per-install files, never published
    hits = []
    for root in (SERVER_DIR, REPO / "claude"):
        for f in root.rglob("*"):
            if not f.is_file() or "__pycache__" in f.parts or ".pytest_cache" in f.parts:
                continue
            if root == SERVER_DIR and any(fnmatch.fnmatch(str(f.relative_to(SERVER_DIR)), p) for p in local):
                continue
            for n, line in enumerate(f.read_text(errors="replace").splitlines(), 1):
                low = line.lower()
                if (PUBLIC_REPO_LEAKS.search(line) and f.name != "test_config_and_prompt.py") or any(t in low for t in terms):
                    hits.append(f"{f.relative_to(REPO)}:{n}: {line.strip()[:80]}")
    assert not hits, "\n".join(hits)


def test_private_terms_file_is_honoured(tmp_path, monkeypatch):
    monkeypatch.setenv("WAKELARK_PRIVATE_TERMS", str(tmp_path / "terms.txt"))
    (tmp_path / "terms.txt").write_text("# comment\nAcme Lane\n\n")
    assert _private_terms() == ["acme lane"]


def test_prompt_v42_lines(br):
    p = br.voice_prompt("Juno")
    assert '"[prefs]"' in p and "12h or 24h" in p and "metric or imperial" in p
    assert "Lead with the answer" in p and "at most three items" in p
    assert "Done, Got it, Sent" in p and "Okay or Sure" in p and "say what could not be done" in p
    assert "as an AI" in p and "without a screen" in p
    assert "years, model numbers" not in p and "years are spoken as years" in p
    assert "Starting it." not in p and "nothing before it" in p


def test_prompt_offers_the_screenshot_directive(br):
    p = br.voice_prompt("Juno")
    assert "[[do: look at my screen]]" in p and "screenshot" in p
    assert "—" not in p


def test_prompt_has_the_location_rules():
    text = (SERVER_DIR / "prompt" / "voice-prompt.md").read_text()
    assert '"[location]"' in text and "[[do: navigate to <name, full address>]]" in text
    assert "Never read the coordinates aloud" in text and "reply with only the tag for the kind of place" in text
    assert "google_maps_client" not in text  # the open-source prompt stays generic


def test_prompt_v51_alarm_lines(br):
    p = br.voice_prompt("Juno")
    # v59: Wakelark keeps its own alarms; Clock alarms are managed in the Clock app.
    assert "[[do: delete the 7 am alarm for tomorrow]]" in p and "[[do: list my alarms]]" in p
    assert "managed in the Clock app" in p and "sets alarms through the Clock app" not in p
    assert "I can't do that on the phone yet." in p
