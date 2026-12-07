"""
Bridge configuration: one .env file (KEY=VALUE), every key optional.

WHY a .env file: it holds what belongs to the machine (where to listen, which folder Claude
works in, the access token, an optional API key) and stays out of git. What a user changes on
the go (the assistant's name, message sharing, which phone commands are off) comes from the
app with each request, never from here. `python -m wakelark_bridge setup` writes this file
from your answers; .env.example documents every key.

Unknown keys are an error, not ignored: a typo such as WAKELARK_TOKN would otherwise run the
bridge with no auth.
"""
import os
import re
import shlex
import shutil
from dataclasses import dataclass, field
from pathlib import Path

from . import tasks

HERE = Path(__file__).resolve().parent.parent  # the repo's server/ folder
DEFAULT_PROMPT = HERE / "prompt" / "voice-prompt.md"
DEFAULT_ENV = HERE / ".env"
'''
Not a fixed list: Claude Code adds and renames modes between versions ("manual", "auto" and
"dontAsk" all appeared during 2026), and `claude` itself rejects a bad one at spawn with a
clear error. Only the shape is checked here, so the value can never smuggle in another flag.
'''
PERMISSION_MODE = re.compile(r"^[A-Za-z]*$")
NOTES_STYLES = ("daily", "topic")
# claude --effort levels. Empty means Claude Code's own default for the model.
EFFORTS = ("low", "medium", "high", "xhigh", "max")
LOOPBACK = ("127.0.0.1", "::1", "localhost")


class ConfigError(ValueError):
    """A config file the bridge cannot run with; the message says which key and why."""


@dataclass
class Config:
    # server
    bind: str = "127.0.0.1"
    port: int = 8091
    token: str = ""
    require_token: bool = False  # WAKELARK_REQUIRE_TOKEN: refuse a request without a known token, except from this machine (phones.py)
    # Claude Code. The API key is held only to hand to the claude child process (child_env);
    # repr=False keeps it out of any log line that prints the config.
    workdir: Path = field(default_factory=Path.home)
    claude_bin: str = "claude"
    api_key: str = field(default="", repr=False)
    model: str = "haiku"
    look_model: str = "sonnet"
    watch_model: str = "haiku"
    effort: str = ""
    look_effort: str = "low"
    permission_mode: str = ""
    extra_args: list[str] = field(default_factory=list)
    idle_reap_minutes: int = 20
    # the assistant. assistant_name is only the fallback until the app sends its own.
    user_name: str = ""
    assistant_name: str = "Assistant"
    prompt_file: Path = DEFAULT_PROMPT
    # paths
    log_dir: Path = field(default_factory=lambda: Path.home() / ".local" / "state" / "wakelark")
    apk_path: Path | None = None
    # What this computer can do for the voice session (capabilities.example.md); next to the .env file, optional.
    capabilities_file: Path | None = None
    wake_clip_dir: Path | None = None
    retention_days: int = 60
    # notes (used by the takeanote skill through the child environment, see child_env)
    notes_dir: Path | None = None
    notes_style: str = "daily"
    # skills by voice ("skill, <name>, <message>"): on by default; extra folders hold more skills
    skills_by_voice: bool = True
    skill_dirs: list[Path] = field(default_factory=list)
    # skill profiles (GET /v1/profiles): a skill conversation runs on its own model, then returns to `model`
    skill_model: str = "sonnet"
    profile_idle_minutes: int = 10
    # hooks, all off by default
    corrections_file: Path | None = None
    confirm_gate: bool = False
    confirm_gate_hook: Path | None = None
    status_file: Path | None = None
    remind_hook: str = ""
    pre_turn_hook: str = ""
    answer_hook: str = ""
    # alerts for the phone (alerts.py), both off by default
    alerts_file: Path | None = None
    alerts_failures_only: bool = False  # WAKELARK_ALERTS_FAILURES_ONLY: the phone gets only alerts that read as a failure
    questions_dir: Path | None = None
    audio_dir: Path | None = None
    # the 3D viewer on demand (cadviewer.py): a Python that has ocp_vscode and build123d, and the folder holding the models and renders
    viewer_python: Path | None = None
    cad_dir: Path | None = None
    viewer_port: int = 3939
    viewer_idle_minutes: int = 15
    # tasks (tasks.py): one plug-in source, a command or a JSON file; neither means off. Rig requests use the fixture file.
    tasks_command: str = ""
    tasks_file: Path | None = None
    tasks_test_file: Path | None = None

    @property
    def tasks_enabled(self) -> bool:
        return bool(self.tasks_command or self.tasks_file)

    def resolved_claude_bin(self) -> str:
        """An absolute path when the binary is on PATH; else the name, so the spawn error names it."""
        return shutil.which(self.claude_bin) or self.claude_bin

    @property
    def clip_dir(self) -> Path:
        return self.wake_clip_dir or (self.log_dir / "wakeclips")

    @property
    def tasks_test_path(self) -> Path:
        """The read-only seed for rig task requests; a missing file falls back to built-in invented tasks (tasks.test_copy)."""
        return self.tasks_test_file or (HERE.parent.parent / "wakelark-test-rig" / "tasks-fixture.json")

    def tasks_test_dir(self) -> Path:
        return self.log_dir / "tasks-test"

    @property
    def auth_mode(self) -> str:
        return "API key" if self.api_key else "Claude sign-in on this machine"

    def child_env(self, rig: str | None = None, session_id: str = "") -> dict[str, str]:
        """
        The environment for every claude child process. Auth is decided by this file alone:
        an ANTHROPIC_API_KEY inherited from the service's environment is dropped, and the one
        from .env (if any) is added, so "subscription" and "API key" cannot silently swap. The
        key goes to the claude child and nowhere else. Never handles Claude sign-in credentials:
        with no key, the unmodified claude binary uses its own login.
        """
        env = {k: v for k, v in os.environ.items() if k != "ANTHROPIC_API_KEY"}
        if self.api_key:
            env["ANTHROPIC_API_KEY"] = self.api_key
        if self.notes_dir is not None:
            env["WAKELARK_NOTES_DIR"] = str(self.notes_dir)
            env["WAKELARK_NOTES_STYLE"] = self.notes_style
        # Where the takeanote skill leaves its undo record (see writemode.py); the bridge reads it.
        env["WAKELARK_UNDO_FILE"] = str(self.log_dir / "undo.json")
        # The voice session's tasks.py reads its source from here. A rig session gets the fixture, never the real source.
        for k in ("WAKELARK_TASKS_COMMAND", "WAKELARK_TASKS_FILE"):
            env.pop(k, None)
        if self.tasks_enabled:
            if rig:
                env["WAKELARK_TASKS_FILE"] = str(tasks.test_copy(self.tasks_test_path, self.tasks_test_dir(), rig))
            elif self.tasks_command:
                env["WAKELARK_TASKS_COMMAND"] = self.tasks_command
            else:
                env["WAKELARK_TASKS_FILE"] = str(self.tasks_file)
            if rig:
                env["WAKELARK_TASKS_KIND"] = "test"
            env["WAKELARK_TASKS_STATE"] = str(self.log_dir / "tasks-state" / (session_id or "none"))  # per session: staged write and turn counter (tasks.py)
        return env


# ---------------------------------------------------------------- the .env file

KEY_LINE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")


def parse_env(text: str, where: str = ".env") -> dict[str, str]:
    """
    KEY=VALUE lines. Blank lines and lines starting with # are skipped, "export " is allowed,
    a value may be in single or double quotes (no escapes), and an unquoted value ends at
    " #". A key given twice is an error: the second would silently win.
    """
    out: dict[str, str] = {}
    for n, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[len("export "):].lstrip()
        key, sep, val = line.partition("=")
        key, val = key.strip(), val.strip()
        if not sep or not KEY_LINE.match(key):
            raise ConfigError(f"{where}:{n}: expected KEY=VALUE")
        if val[:1] in ("'", '"'):
            end = val.find(val[0], 1)
            rest = val[end + 1:].strip() if end > 0 else "x"
            if end < 0 or (rest and not rest.startswith("#")):
                raise ConfigError(f"{where}:{n}: {key} has an unclosed or misplaced quote")
            val = val[1:end]
        else:
            val = re.split(r"\s#", val, maxsplit=1)[0].strip()
        if key in out:
            raise ConfigError(f"{where}:{n}: {key} is set twice")
        out[key] = val
    return out


def _path(v: str, base: Path, key: str) -> Path:
    if not v.strip():
        raise ConfigError(f"{key} must be a non-empty path")
    p = Path(os.path.expandvars(v)).expanduser()
    return p if p.is_absolute() else (base / p)


def _opt_path(v: str | None, base: Path, key: str) -> Path | None:
    return None if v in (None, "") else _path(v, base, key)


def _int(v: str, key: str) -> int:
    if not re.fullmatch(r"\d+", v.strip()):
        raise ConfigError(f"{key} must be a whole number")
    return int(v)


def _hook(v: str, key: str) -> str:
    """A hook command line (WAKELARK_REMIND_HOOK, WAKELARK_PRE_TURN_HOOK, WAKELARK_ANSWER_HOOK), kept as one string; empty means off. Must split like a shell line."""
    v = v.strip()
    if not v:
        return ""
    try:
        parts = shlex.split(v)
    except ValueError as e:
        raise ConfigError(f"{key}: {e}") from None
    if not parts or "\n" in v:
        raise ConfigError(f"{key} must be one command line")
    return v


TRUE, FALSE = {"true", "1", "yes", "on"}, {"false", "0", "no", "off"}


def _bool(v: str, key: str) -> bool:
    low = v.strip().lower()
    if low in TRUE:
        return True
    if low in FALSE:
        return False
    raise ConfigError(f"{key} must be on or off (true/false, yes/no, 1/0)")


KNOWN = (
    "WAKELARK_BIND", "WAKELARK_PORT", "WAKELARK_TOKEN", "WAKELARK_REQUIRE_TOKEN",
    "WAKELARK_WORKDIR", "WAKELARK_CLAUDE_BIN", "WAKELARK_MODEL", "WAKELARK_LOOK_MODEL", "WAKELARK_WATCH_MODEL",
    "WAKELARK_EFFORT", "WAKELARK_LOOK_EFFORT",
    "WAKELARK_PERMISSION_MODE", "WAKELARK_EXTRA_ARGS", "WAKELARK_IDLE_REAP_MINUTES",
    "WAKELARK_USER_NAME", "WAKELARK_PROMPT_FILE",
    "WAKELARK_LOG_DIR", "WAKELARK_RETENTION_DAYS", "WAKELARK_APK_PATH", "WAKELARK_WAKE_CLIP_DIR",
    "WAKELARK_NOTES_DIR", "WAKELARK_NOTES_STYLE", "WAKELARK_SKILLS_BY_VOICE", "WAKELARK_SKILL_DIRS",
    "WAKELARK_SKILL_MODEL", "WAKELARK_PROFILE_IDLE_MINUTES",
    "WAKELARK_CORRECTIONS_FILE", "WAKELARK_CONFIRM_GATE", "WAKELARK_CONFIRM_GATE_HOOK", "WAKELARK_STATUS_FILE", "WAKELARK_REMIND_HOOK",
    "WAKELARK_PRE_TURN_HOOK", "WAKELARK_ANSWER_HOOK", "WAKELARK_ALERTS_FILE", "WAKELARK_ALERTS_FAILURES_ONLY", "WAKELARK_QUESTIONS_DIR", "WAKELARK_AUDIO_DIR",
    "WAKELARK_VIEWER_PYTHON", "WAKELARK_CAD_DIR", "WAKELARK_VIEWER_PORT", "WAKELARK_VIEWER_IDLE_MINUTES",
    "WAKELARK_TASKS_COMMAND", "WAKELARK_TASKS_FILE", "WAKELARK_TASKS_TEST_FILE",
    "ANTHROPIC_API_KEY",
)


def from_env(env: dict[str, str], base: Path) -> Config:
    """
    Build a Config from parsed .env pairs. Relative paths resolve against `base` (the .env
    file's folder). Any key that is not one of KNOWN is an error.
    """
    unknown = sorted(set(env) - set(KNOWN))
    if unknown:
        raise ConfigError(f"unknown key(s): {', '.join(unknown)} (see .env.example)")
    d = Config()
    g = env.get

    def opt(key, default, fn=lambda v, k: v):
        return fn(g(key), key) if g(key) not in (None, "") else default

    extra: list[str] = []
    if g("WAKELARK_EXTRA_ARGS", "").strip():
        try:
            extra = [os.path.expanduser(os.path.expandvars(x)) for x in shlex.split(g("WAKELARK_EXTRA_ARGS"))]
        except ValueError as e:
            raise ConfigError(f"WAKELARK_EXTRA_ARGS: {e}") from None
    cfg = Config(
        bind=opt("WAKELARK_BIND", d.bind, lambda v, k: v.strip()),
        port=opt("WAKELARK_PORT", d.port, _int),
        token=g("WAKELARK_TOKEN", "").strip(),
        require_token=_bool(g("WAKELARK_REQUIRE_TOKEN", "off"), "WAKELARK_REQUIRE_TOKEN"),
        workdir=opt("WAKELARK_WORKDIR", d.workdir, lambda v, k: _path(v, base, k)),
        claude_bin=opt("WAKELARK_CLAUDE_BIN", d.claude_bin, lambda v, k: os.path.expanduser(v.strip())),
        api_key=g("ANTHROPIC_API_KEY", "").strip(),
        model=opt("WAKELARK_MODEL", d.model, lambda v, k: v.strip()),
        look_model=opt("WAKELARK_LOOK_MODEL", d.look_model, lambda v, k: v.strip()),
        watch_model=opt("WAKELARK_WATCH_MODEL", d.watch_model, lambda v, k: v.strip()),
        effort=g("WAKELARK_EFFORT", "").strip().lower(),
        look_effort=opt("WAKELARK_LOOK_EFFORT", d.look_effort, lambda v, k: v.strip().lower()),
        permission_mode=g("WAKELARK_PERMISSION_MODE", "").strip(),
        extra_args=extra,
        idle_reap_minutes=opt("WAKELARK_IDLE_REAP_MINUTES", d.idle_reap_minutes, _int),
        user_name=g("WAKELARK_USER_NAME", "").strip(),
        prompt_file=opt("WAKELARK_PROMPT_FILE", d.prompt_file, lambda v, k: _path(v, base, k)),
        log_dir=opt("WAKELARK_LOG_DIR", d.log_dir, lambda v, k: _path(v, base, k)),
        capabilities_file=base / "capabilities.md",
        apk_path=_opt_path(g("WAKELARK_APK_PATH"), base, "WAKELARK_APK_PATH"),
        wake_clip_dir=_opt_path(g("WAKELARK_WAKE_CLIP_DIR"), base, "WAKELARK_WAKE_CLIP_DIR"),
        retention_days=opt("WAKELARK_RETENTION_DAYS", d.retention_days, _int),
        notes_dir=_opt_path(g("WAKELARK_NOTES_DIR"), base, "WAKELARK_NOTES_DIR"),
        notes_style=opt("WAKELARK_NOTES_STYLE", d.notes_style, lambda v, k: v.strip().lower()),
        skills_by_voice=opt("WAKELARK_SKILLS_BY_VOICE", d.skills_by_voice, _bool),
        skill_dirs=[_path(x, base, "WAKELARK_SKILL_DIRS") for x in g("WAKELARK_SKILL_DIRS", "").split(os.pathsep) if x.strip()],
        skill_model=opt("WAKELARK_SKILL_MODEL", d.skill_model, lambda v, k: v.strip()),
        profile_idle_minutes=opt("WAKELARK_PROFILE_IDLE_MINUTES", d.profile_idle_minutes, _int),
        corrections_file=_opt_path(g("WAKELARK_CORRECTIONS_FILE"), base, "WAKELARK_CORRECTIONS_FILE"),
        confirm_gate=opt("WAKELARK_CONFIRM_GATE", d.confirm_gate, _bool),
        confirm_gate_hook=_opt_path(g("WAKELARK_CONFIRM_GATE_HOOK"), base, "WAKELARK_CONFIRM_GATE_HOOK"),
        status_file=_opt_path(g("WAKELARK_STATUS_FILE"), base, "WAKELARK_STATUS_FILE"),
        remind_hook=_hook(g("WAKELARK_REMIND_HOOK", ""), "WAKELARK_REMIND_HOOK"),
        pre_turn_hook=_hook(g("WAKELARK_PRE_TURN_HOOK", ""), "WAKELARK_PRE_TURN_HOOK"),
        answer_hook=_hook(g("WAKELARK_ANSWER_HOOK", ""), "WAKELARK_ANSWER_HOOK"),
        alerts_file=_opt_path(g("WAKELARK_ALERTS_FILE"), base, "WAKELARK_ALERTS_FILE"),
        alerts_failures_only=_bool(g("WAKELARK_ALERTS_FAILURES_ONLY", "off"), "WAKELARK_ALERTS_FAILURES_ONLY"),
        questions_dir=_opt_path(g("WAKELARK_QUESTIONS_DIR"), base, "WAKELARK_QUESTIONS_DIR"),
        audio_dir=_opt_path(g("WAKELARK_AUDIO_DIR"), base, "WAKELARK_AUDIO_DIR"),
        viewer_python=_opt_path(g("WAKELARK_VIEWER_PYTHON"), base, "WAKELARK_VIEWER_PYTHON"),
        cad_dir=_opt_path(g("WAKELARK_CAD_DIR"), base, "WAKELARK_CAD_DIR"),
        viewer_port=opt("WAKELARK_VIEWER_PORT", d.viewer_port, _int),
        viewer_idle_minutes=opt("WAKELARK_VIEWER_IDLE_MINUTES", d.viewer_idle_minutes, _int),
        tasks_command=_hook(g("WAKELARK_TASKS_COMMAND", ""), "WAKELARK_TASKS_COMMAND"),
        tasks_file=_opt_path(g("WAKELARK_TASKS_FILE"), base, "WAKELARK_TASKS_FILE"),
        tasks_test_file=_opt_path(g("WAKELARK_TASKS_TEST_FILE"), base, "WAKELARK_TASKS_TEST_FILE"),
    )
    if not cfg.bind:
        raise ConfigError("WAKELARK_BIND must not be empty")
    if not 1 <= cfg.port <= 65535:
        raise ConfigError("WAKELARK_PORT must be 1-65535")
    if not PERMISSION_MODE.match(cfg.permission_mode):
        raise ConfigError("WAKELARK_PERMISSION_MODE must be a single word such as acceptEdits (see claude --help)")
    if cfg.idle_reap_minutes < 1 or cfg.retention_days < 1:
        raise ConfigError("WAKELARK_IDLE_REAP_MINUTES and WAKELARK_RETENTION_DAYS must be at least 1")
    if not 1 <= cfg.viewer_port <= 65535 or cfg.viewer_idle_minutes < 1:
        raise ConfigError("WAKELARK_VIEWER_PORT must be 1-65535 and WAKELARK_VIEWER_IDLE_MINUTES at least 1")
    if cfg.profile_idle_minutes < 1:
        raise ConfigError("WAKELARK_PROFILE_IDLE_MINUTES must be at least 1")
    for key, val in (("WAKELARK_EFFORT", cfg.effort), ("WAKELARK_LOOK_EFFORT", cfg.look_effort)):
        if val and val not in EFFORTS:
            raise ConfigError(f"{key} must be empty or one of: {', '.join(EFFORTS)}")
    if cfg.notes_style not in NOTES_STYLES:
        raise ConfigError(f"WAKELARK_NOTES_STYLE must be one of: {', '.join(NOTES_STYLES)}")
    if cfg.tasks_command and cfg.tasks_file:
        raise ConfigError("set only one of WAKELARK_TASKS_COMMAND and WAKELARK_TASKS_FILE")
    if cfg.confirm_gate_hook and not cfg.confirm_gate:
        raise ConfigError("WAKELARK_CONFIRM_GATE_HOOK is set but WAKELARK_CONFIRM_GATE is off")
    return cfg


def load(path: str | Path) -> Config:
    path = Path(path).expanduser()
    try:
        text = path.read_text()
    except FileNotFoundError:
        raise ConfigError(f"config file not found: {path} (run: python3 -m wakelark_bridge setup)") from None
    except (OSError, UnicodeDecodeError) as e:
        raise ConfigError(f"{path}: {e}") from None
    return from_env(parse_env(text, path.name), path.resolve().parent)


def check(cfg: Config) -> list[str]:
    """Problems worth stopping for at startup. Kept out of from_env so tests can build configs freely."""
    problems = []
    if not cfg.workdir.is_dir():
        problems.append(f"WAKELARK_WORKDIR does not exist: {cfg.workdir}")
    if not cfg.prompt_file.is_file():
        problems.append(f"WAKELARK_PROMPT_FILE not found: {cfg.prompt_file}")
    if shutil.which(cfg.claude_bin) is None and not Path(cfg.claude_bin).is_file():
        problems.append(f"claude binary not found: {cfg.claude_bin} (install Claude Code or set WAKELARK_CLAUDE_BIN)")
    for key, hook in (("WAKELARK_REMIND_HOOK", cfg.remind_hook), ("WAKELARK_PRE_TURN_HOOK", cfg.pre_turn_hook),
                      ("WAKELARK_ANSWER_HOOK", cfg.answer_hook),
                      ("WAKELARK_TASKS_COMMAND", cfg.tasks_command)):
        if hook:
            first = os.path.expanduser(shlex.split(hook)[0])
            if shutil.which(first) is None and not Path(first).is_file():
                problems.append(f"{key} command not found: {first}")
    for key in ("corrections_file", "confirm_gate_hook"):
        v = getattr(cfg, key)
        if v is not None and not v.is_file():
            problems.append(f"WAKELARK_{key.upper()} not found: {v}")
    return problems


def warnings(cfg: Config) -> list[str]:
    """Things worth saying but not worth refusing to start for."""
    out = []
    if cfg.bind not in LOOPBACK and not cfg.token:
        out.append(f"listening on {cfg.bind} with no WAKELARK_TOKEN: anyone who can reach this port can drive a "
                   "Claude Code session that runs tools. Set a token (see README, Security).")
    if cfg.notes_dir is not None and not cfg.notes_dir.is_dir():
        out.append(f"WAKELARK_NOTES_DIR does not exist yet: {cfg.notes_dir}")
    return out
