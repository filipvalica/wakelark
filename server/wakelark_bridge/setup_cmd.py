"""
One-time setup:  python3 -m wakelark_bridge setup

Checks that Claude Code is installed and signed in (or that an API key is given), asks the
machine-level questions, writes .env (owner-only, mode 0600), installs the systemd user unit
with the right paths, and prints the address and token to enter in the app's guided setup.

Interactive by default. Every question has a flag, and --non-interactive never prompts, which
is how the tests (and scripted installs) run it.

Signing in is Claude Code's own job: this module only asks `claude auth status` whether a
sign-in exists and reads one yes/no from the answer. It never reads, copies or stores Claude
sign-in credentials. An API key, if you choose that route, is written to .env and handed to
the claude program only (config.Config.child_env).
"""
import argparse
import getpass
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
from pathlib import Path

from . import config

SERVER_DIR = config.HERE
UNIT_EXAMPLE = SERVER_DIR / "wakelark-bridge.service.example"
UNIT_NAME = "wakelark-bridge.service"


class SetupError(Exception):
    """Something setup cannot continue past; the message says what to do."""


# ---------------------------------------------------------------- checking Claude Code

def check_claude(claude_bin: str = "claude") -> tuple[str, str]:
    """
    (state, message) with state one of "ok", "not_installed", "not_signed_in", "unknown".
    "unknown" means the program is there but could not say (an older Claude Code without
    `claude auth status`, or a timeout); that is a warning, not a stop.
    """
    exe = shutil.which(os.path.expanduser(claude_bin))
    if exe is None:
        return "not_installed", (f"Claude Code was not found ({claude_bin}). Install it from "
                                 "https://code.claude.com/docs/en/overview and run `claude` once to sign in.")
    # Run without any inherited API key, so the answer is about a real sign-in.
    env = {k: v for k, v in os.environ.items() if k != "ANTHROPIC_API_KEY"}
    try:
        r = subprocess.run([exe, "auth", "status", "--json"], capture_output=True, text=True, timeout=30, env=env)
    except (OSError, subprocess.TimeoutExpired):
        return "unknown", "Claude Code is installed, but `claude auth status` did not answer."
    try:
        signed_in = json.loads(r.stdout).get("loggedIn")
    except (json.JSONDecodeError, AttributeError):
        signed_in = None
    if signed_in is True:
        return "ok", "Claude Code is installed and signed in."
    if signed_in is False:
        return "not_signed_in", "Claude Code is installed but not signed in. Run `claude` once and sign in."
    return "unknown", "Claude Code is installed; this version could not report its sign-in status."


def tailscale_ip() -> str | None:
    exe = shutil.which("tailscale")
    if exe is None:
        return None
    try:
        r = subprocess.run([exe, "ip", "-4"], capture_output=True, text=True, timeout=3)
    except (OSError, subprocess.TimeoutExpired):
        return None
    first = (r.stdout or "").split()[:1]
    return first[0] if first and re.fullmatch(r"\d+\.\d+\.\d+\.\d+", first[0]) else None


# ---------------------------------------------------------------- writing .env and the unit

def _env_value(v: str) -> str:
    return f'"{v}"' if re.search(r"[\s#'\"]", v) else v


def build_env_text(a: dict) -> str:
    """The .env text for a dict of answers (keys are the WAKELARK_* names). Order is for the reader."""
    sections = [
        ("Network", ["WAKELARK_BIND", "WAKELARK_PORT", "WAKELARK_TOKEN"]),
        ("Claude Code", ["WAKELARK_WORKDIR", "WAKELARK_CLAUDE_BIN", "WAKELARK_MODEL", "WAKELARK_LOOK_MODEL",
                         "WAKELARK_EFFORT", "WAKELARK_PERMISSION_MODE", "WAKELARK_EXTRA_ARGS"]),
        ("Signing in (leave ANTHROPIC_API_KEY out to use your Claude sign-in on this machine)", ["ANTHROPIC_API_KEY"]),
        ("About you and your notes", ["WAKELARK_USER_NAME", "WAKELARK_NOTES_DIR", "WAKELARK_NOTES_STYLE"]),
        ("Hooks", ["WAKELARK_CONFIRM_GATE"]),
    ]
    out = ["# Written by `python3 -m wakelark_bridge setup`. Every other key is in .env.example.",
           "# This file holds secrets (the token, maybe an API key): keep it private and out of git.", ""]
    for title, keys in sections:
        lines = [f"{k}={_env_value(str(a[k]))}" for k in keys if a.get(k) not in (None, "")]
        if lines:
            out += [f"# {title}"] + lines + [""]
    return "\n".join(out)


def write_private(path: Path, text: str) -> None:
    """Create/replace `path` readable only by its owner. The mode is set at creation, so the secret is never world-readable."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(text)
    os.chmod(path, 0o600)  # an existing, wider file keeps its old mode through O_CREAT


def _unit_arg(s: str) -> str:
    """One word of a systemd command line: % and $ doubled, double-quoted when it holds a space."""
    s = str(s).replace("%", "%%").replace("$", "$$")
    return '"' + s.replace('"', '\\"') + '"' if re.search(r"\s", s) else s


def render_unit(example: str, server_dir: Path, python: str, env_file: Path, path_dirs: list[str]) -> str:
    """The example unit with this machine's paths. Only the four path-bearing lines change."""
    base = f"{_unit_arg(python)} -m wakelark_bridge --env-file {_unit_arg(env_file)}"
    lines = []
    for line in example.splitlines():
        if line.startswith("WorkingDirectory="):
            line = f"WorkingDirectory={_unit_arg(server_dir)}"
        elif line.startswith("Environment=PATH="):
            line = "Environment=PATH=" + ":".join(dict.fromkeys(path_dirs)).replace("%", "%%")
        elif line.startswith("ExecStartPre="):
            line = f"ExecStartPre={base} --check"
        elif line.startswith("ExecStart="):
            line = f"ExecStart={base}"
        lines.append(line)
    return "\n".join(lines) + "\n"


def install_unit(unit_dir: Path, claude_bin: str, env_file: Path) -> Path:
    claude_dir = os.path.dirname(shutil.which(os.path.expanduser(claude_bin)) or "")
    path_dirs = [d for d in (claude_dir, str(Path.home() / ".local" / "bin"), "/usr/local/bin", "/usr/bin", "/bin") if d]
    text = render_unit(UNIT_EXAMPLE.read_text(), SERVER_DIR, sys.executable, env_file.resolve(), path_dirs)
    unit_dir.mkdir(parents=True, exist_ok=True)
    path = unit_dir / UNIT_NAME
    path.write_text(text)
    return path


# ---------------------------------------------------------------- questions

def ask(question: str, default: str = "", check=None, secret: bool = False) -> str:
    """Prompt until `check(answer)` (which raises ValueError with a message) accepts. Enter takes the default."""
    while True:
        hint = f" [{default}]" if default and not secret else ""
        raw = (getpass.getpass if secret else input)(f"{question}{hint}: ").strip()
        answer = raw or default
        try:
            if check:
                check(answer)
            return answer
        except ValueError as e:
            print(f"  {e}")


def install_skill(workdir: Path, name: str = "takeanote") -> tuple[str, Path | None]:
    """
    Copy claude/skills/<name> into <workdir>/.claude/skills/ so the voice session finds it. Never
    overwrites: a skill folder that is already there may be the user's edited copy.
    Returns ("installed" | "exists" | "missing", destination).
    """
    src = config.HERE.parent / "claude" / "skills" / name
    dest = workdir / ".claude" / "skills" / name
    if not (src / "SKILL.md").is_file():
        return "missing", None
    if dest.exists():
        return "exists", dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(src, dest, ignore=shutil.ignore_patterns("__pycache__"))
    return "installed", dest


def ask_yes(question: str, default: bool) -> bool:
    raw = input(f"{question} [{'Y/n' if default else 'y/N'}]: ").strip().lower()
    return default if not raw else raw.startswith("y")


def _valid_port(v: str) -> None:
    if not v.isdigit() or not 1 <= int(v) <= 65535:
        raise ValueError("a port is a number from 1 to 65535")


def _valid_dir(v: str) -> None:
    if not Path(os.path.expandvars(v)).expanduser().is_dir():
        raise ValueError("that folder does not exist")


def _valid_style(v: str) -> None:
    if v not in config.NOTES_STYLES:
        raise ValueError("type daily or topic")


def _valid_key(v: str) -> None:
    if not v:
        raise ValueError("a key is required for this choice")


def _valid_opt_dir(v: str) -> None:
    if v:
        _valid_dir(v)


# ---------------------------------------------------------------- the command

def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(prog="wakelark_bridge setup",
                                 description="One-time server setup: checks, .env, systemd unit, app address and token.")
    ap.add_argument("--env-file", default=str(config.DEFAULT_ENV), help="where to write the settings (default: server/.env)")
    ap.add_argument("--non-interactive", action="store_true", help="never prompt; use flags and defaults")
    ap.add_argument("--force", action="store_true", help="overwrite an existing .env without asking")
    ap.add_argument("--skip-claude-check", action="store_true", help="do not look for or test the claude program")
    ap.add_argument("--claude-bin", default="claude")
    ap.add_argument("--auth", choices=("subscription", "api-key"), help="how Claude signs in (default: subscription)")
    ap.add_argument("--api-key", help="with --auth api-key; or set ANTHROPIC_API_KEY in this shell")
    ap.add_argument("--bind", help="address to listen on (default: your Tailscale address if found, else 127.0.0.1)")
    ap.add_argument("--port", help="port (default 8091)")
    tok = ap.add_mutually_exclusive_group()
    tok.add_argument("--token", help="access token (default: a new random one)")
    tok.add_argument("--no-token", action="store_true", help="no access token (not recommended)")
    ap.add_argument("--workdir", help="folder Claude works in (default: your home folder)")
    ap.add_argument("--model", help="conversation model (default haiku)")
    ap.add_argument("--look-model", help="camera model (default sonnet)")
    ap.add_argument("--effort", choices=config.EFFORTS, help="conversation thinking effort (default: Claude Code's)")
    ap.add_argument("--user-name", help="your name, for the assistant")
    ap.add_argument("--notes-dir", help="where notes are kept (optional)")
    ap.add_argument("--notes-style", choices=config.NOTES_STYLES, help="daily or topic (default daily)")
    gate = ap.add_mutually_exclusive_group()
    gate.add_argument("--confirm-gate", dest="confirm_gate", action="store_true", default=None,
                      help="ask for a spoken yes before changes")
    gate.add_argument("--no-confirm-gate", dest="confirm_gate", action="store_false")
    skills = ap.add_mutually_exclusive_group()
    skills.add_argument("--install-skills", dest="install_skills", action="store_true", default=None,
                        help="copy the takeanote skill into the working folder (default when a notes folder is set)")
    skills.add_argument("--no-install-skills", dest="install_skills", action="store_false")
    ap.add_argument("--unit-dir", default=str(Path.home() / ".config" / "systemd" / "user"),
                    help="where to put the systemd user unit")
    ap.add_argument("--no-unit", action="store_true", help="do not install the systemd unit")
    ap.add_argument("--enable", action="store_true", help="also enable and start the unit with systemctl --user")
    return ap


def main(argv=None) -> int:
    args = build_parser().parse_args(argv)
    try:
        return run(args)
    except SetupError as e:
        print(f"setup stopped: {e}", file=sys.stderr)
        return 2
    except (EOFError, KeyboardInterrupt):
        print("\nsetup cancelled; nothing was written.", file=sys.stderr)
        return 130


def run(args) -> int:
    interactive = not args.non_interactive
    say = print
    say("Wakelark server setup")
    say(f"- Python {sys.version_info.major}.{sys.version_info.minor}: ok")

    # 1. Claude Code
    state = "skipped"
    if not args.skip_claude_check:
        state, msg = check_claude(args.claude_bin)
        say(f"- {msg}")
        if state == "not_installed":
            raise SetupError("install Claude Code first, then run setup again (or --skip-claude-check to write .env anyway).")

    # 2. How Claude signs in
    shell_key = os.environ.get("ANTHROPIC_API_KEY", "").strip()
    auth = args.auth
    if auth is None:
        if interactive and state != "ok":
            print("Claude is not signed in on this machine. You can sign in later (run `claude`) or use an API key.")
            auth = "api-key" if ask_yes("Use an Anthropic API key instead?", bool(shell_key)) else "subscription"
        else:
            auth = "subscription"
    api_key = ""
    if auth == "api-key":
        api_key = (args.api_key or shell_key or "").strip()
        if not api_key and interactive:
            api_key = ask("Anthropic API key (typing is hidden)", secret=True, check=_valid_key)
        if not api_key:
            raise SetupError("--auth api-key needs --api-key or ANTHROPIC_API_KEY in this shell.")
    elif state == "not_signed_in":
        say("  Not signed in yet: run `claude` once and sign in before starting the bridge.")
    if auth == "subscription":
        say("- Using your own Claude sign-in. One subscription is for one person: do not serve other people's phones from it.")

    # 3. The machine questions
    def pick(flag, question, default, check=None):
        if flag is not None:
            return flag
        return ask(question, default, check) if interactive else default

    ts = tailscale_ip()
    bind = pick(args.bind, "Address to listen on (Tailscale or LAN address so the phone can reach it)", ts or "127.0.0.1")
    port = pick(args.port, "Port", "8091", _valid_port)
    if args.no_token:
        token = ""
    elif args.token:
        token = args.token.strip()
    elif interactive:
        token = ask("Access token (Enter for a new random one, 'none' for no token)", "")
        token = "" if token.lower() == "none" else (token or secrets.token_urlsafe(32))
    else:
        token = secrets.token_urlsafe(32)
    workdir = pick(args.workdir, "Folder Claude should work in", str(Path.home()), _valid_dir)
    user_name = pick(args.user_name, "Your name (so the assistant can address you, optional)", "")
    notes_dir = pick(args.notes_dir, "Notes folder (optional, Enter to skip)", "", _valid_opt_dir)
    notes_style = pick(args.notes_style, "Notes style: daily (one file per day) or topic (a folder per topic)", "daily", _valid_style) \
        if notes_dir else "daily"
    gate = args.confirm_gate if args.confirm_gate is not None else (
        ask_yes("Require a spoken yes before Claude changes or deletes anything?", False) if interactive else False)

    answers = {
        "WAKELARK_BIND": bind, "WAKELARK_PORT": port, "WAKELARK_TOKEN": token,
        "WAKELARK_WORKDIR": str(Path(os.path.expandvars(workdir)).expanduser().resolve()),
        "WAKELARK_CLAUDE_BIN": args.claude_bin if args.claude_bin != "claude" else "",
        "WAKELARK_MODEL": args.model or "", "WAKELARK_LOOK_MODEL": args.look_model or "",
        "WAKELARK_EFFORT": args.effort or "",
        "ANTHROPIC_API_KEY": api_key, "WAKELARK_USER_NAME": user_name,
        "WAKELARK_NOTES_DIR": str(Path(os.path.expandvars(notes_dir)).expanduser().resolve()) if notes_dir else "",
        "WAKELARK_NOTES_STYLE": notes_style if notes_dir else "",
        "WAKELARK_CONFIRM_GATE": "on" if gate else "off",
    }
    text = build_env_text(answers)
    # Prove the file loads before writing it anywhere: a bad answer stops here, not at first start.
    try:
        config.from_env(config.parse_env(text), Path(args.env_file).expanduser().resolve().parent)
    except config.ConfigError as e:
        raise SetupError(f"those answers do not make a valid config: {e}") from None

    # 4. Write .env
    env_path = Path(args.env_file).expanduser()
    if env_path.exists() and not args.force:
        if not interactive or not ask_yes(f"{env_path} already exists. Replace it?", False):
            raise SetupError(f"{env_path} already exists; pass --force to replace it, or edit it by hand.")
    write_private(env_path, text)
    say(f"- Wrote {env_path} (readable only by you).")

    # 4b. The note-taking skill, into the folder Claude works in
    if notes_dir or args.install_skills:
        want = args.install_skills if args.install_skills is not None else (
            ask_yes("Install the note-taking skill (takeanote) into that folder?", True) if interactive else True)
        if want:
            skill_state, dest = install_skill(Path(answers["WAKELARK_WORKDIR"]))
            say({"installed": f"- Installed the takeanote skill at {dest}",
                 "exists": f"- The takeanote skill is already at {dest}; left as it is.",
                 "missing": "- The takeanote skill was not found next to this server folder; copy claude/skills/takeanote by hand."}[skill_state])
            if skill_state != "missing":
                say("  Let it write notes without a prompt: in that folder's .claude/settings.json allow Bash(python3 *filenote.py *).")

    # 5. systemd unit
    unit_path = None
    started_ok = True
    can_unit = sys.platform.startswith("linux") and not args.no_unit
    if can_unit and interactive and not args.enable:
        can_unit = ask_yes("Install the systemd user unit so the bridge starts automatically?", True)
    if can_unit:
        unit_path = install_unit(Path(args.unit_dir).expanduser(), args.claude_bin, env_path)
        say(f"- Wrote {unit_path}")
        if args.enable or (interactive and ask_yes("Enable and start it now?", True)):
            for cmd in (["systemctl", "--user", "daemon-reload"], ["systemctl", "--user", "enable", "--now", "wakelark-bridge"]):
                try:
                    r = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
                except subprocess.TimeoutExpired:
                    say(f"  `{' '.join(cmd)}` did not finish in 60 seconds.")
                    started_ok = False
                    break
                if r.returncode != 0:
                    say(f"  `{' '.join(cmd)}` failed: {(r.stderr or r.stdout).strip()[:200]}")
                    started_ok = False
                    break
            else:
                say("- Enabled and started. Keep it running while logged out: loginctl enable-linger \"$USER\"")
            if not started_ok:
                say("  Start it by hand: systemctl --user enable --now wakelark-bridge")
                say("  See why it did not start: journalctl --user -u wakelark-bridge")
        else:
            say("  Start it with: systemctl --user daemon-reload && systemctl --user enable --now wakelark-bridge")

    # 6. What to enter in the app
    say("")
    say("Enter this in the app's guided setup:")
    shown = bind if bind not in ("0.0.0.0", "::") else "<this machine's Tailscale or LAN address>"
    say(f"  Server address: {shown}:{port}")
    say(f"  Token:          {token or '(none)'}")
    if bind in config.LOOPBACK:
        say("  Note: this address is reachable only from this machine. Re-run setup with --bind set to your")
        say("  Tailscale or LAN address so the phone can connect.")
    if not token:
        say("  Warning: no token. Anyone who can reach the port can use your Claude session.")
    if unit_path is None:
        say(f"  Run it now with: python3 -m wakelark_bridge --env-file {env_path}")
    return 0 if started_ok else 1


if __name__ == "__main__":
    sys.exit(main())
