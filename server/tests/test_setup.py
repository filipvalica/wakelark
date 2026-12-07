"""
The one-time setup command, on its non-interactive path (and one scripted interactive run).
Everything goes to tmp_path: no test writes a real .env or a real systemd unit.
"""
import stat
import subprocess
import sys
from pathlib import Path

import pytest

from conftest import SERVER_DIR
from wakelark_bridge import config, setup_cmd


def _fake_claude(tmp_path, auth_json='{"loggedIn": true}', rc=0, name="claude"):
    '''A stand-in claude whose `auth status --json` prints exactly `auth_json` (never a real account).'''
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir(exist_ok=True)
    exe = bin_dir / name
    exe.write_text(f"#!/bin/sh\nif [ \"$1 $2\" = \"auth status\" ]; then echo '{auth_json}'; exit {rc}; fi\necho 1.0\n")
    exe.chmod(0o755)
    return str(exe)


def _args(tmp_path, *extra, claude=None):
    return ["--non-interactive", "--env-file", str(tmp_path / "srv" / ".env"), "--unit-dir", str(tmp_path / "units"),
            "--claude-bin", claude or _fake_claude(tmp_path), "--workdir", str(tmp_path), *extra]


def test_non_interactive_setup_writes_a_private_env_that_loads(tmp_path, capsys):
    rc = setup_cmd.main(_args(tmp_path, "--bind", "100.64.0.9", "--port", "9100", "--token", "tok-abc",
                              "--user-name", "Alex Q", "--notes-dir", str(tmp_path), "--notes-style", "topic"))
    out = capsys.readouterr().out
    env = tmp_path / "srv" / ".env"
    assert rc == 0 and env.is_file()
    assert stat.S_IMODE(env.stat().st_mode) == 0o600
    cfg = config.load(env)                                   # the file it wrote is a valid config
    assert (cfg.bind, cfg.port, cfg.token, cfg.user_name) == ("100.64.0.9", 9100, "tok-abc", "Alex Q")
    assert cfg.workdir == tmp_path.resolve() and cfg.notes_dir == tmp_path.resolve() and cfg.notes_style == "topic"
    assert cfg.api_key == "" and cfg.confirm_gate is False
    assert "Server address: 100.64.0.9:9100" in out and "Token:          tok-abc" in out
    assert "installed and signed in" in out


def test_without_a_token_flag_a_random_one_is_made(tmp_path, capsys):
    assert setup_cmd.main(_args(tmp_path, "--bind", "100.64.0.9")) == 0
    tok = config.load(tmp_path / "srv" / ".env").token
    assert len(tok) >= 32 and f"Token:          {tok}" in capsys.readouterr().out


def test_existing_env_is_not_replaced_without_force(tmp_path, capsys):
    (tmp_path / "srv").mkdir()
    (tmp_path / "srv" / ".env").write_text("WAKELARK_PORT=1234\n")
    assert setup_cmd.main(_args(tmp_path)) == 2
    assert "already exists" in capsys.readouterr().err and "1234" in (tmp_path / "srv" / ".env").read_text()
    assert setup_cmd.main(_args(tmp_path, "--force")) == 0
    assert config.load(tmp_path / "srv" / ".env").port == 8091


def test_systemd_unit_gets_this_machines_paths(tmp_path):
    claude = _fake_claude(tmp_path)
    assert setup_cmd.main(["--non-interactive", "--env-file", str(tmp_path / "my dir" / ".env"),
                           "--unit-dir", str(tmp_path / "units"), "--claude-bin", claude, "--workdir", str(tmp_path)]) == 0
    unit = (tmp_path / "units" / "wakelark-bridge.service").read_text()
    env = (tmp_path / "my dir" / ".env").resolve()
    base = f'{sys.executable} -m wakelark_bridge --env-file "{env}"'      # the folder name has a space: quoted
    assert f"WorkingDirectory={SERVER_DIR}\n" in unit
    assert f"ExecStart={base}\n" in unit and f"ExecStartPre={base} --check\n" in unit
    assert str(tmp_path / "bin") in unit.split("Environment=PATH=")[1].splitlines()[0]      # claude's own folder is on PATH
    assert "%h/wakelark" not in unit and "/usr/bin/python3 " not in unit      # the interpreter that ran setup, not a guess


def test_unit_quoting_and_percent_signs():
    assert setup_cmd._unit_arg("/a b/c") == '"/a b/c"' and setup_cmd._unit_arg("/a%b") == "/a%%b"
    text = setup_cmd.render_unit("[Service]\nWorkingDirectory=x\nExecStart=y\nExecStartPre=z\nRestart=on-failure\n",
                                 Path("/srv/w"), "/usr/bin/python3.12", Path("/srv/w/.env"), ["/a", "/a", "/b"])
    assert "WorkingDirectory=/srv/w\n" in text and "ExecStart=/usr/bin/python3.12 -m wakelark_bridge --env-file /srv/w/.env\n" in text
    assert "ExecStartPre=/usr/bin/python3.12 -m wakelark_bridge --env-file /srv/w/.env --check\n" in text
    assert "Restart=on-failure" in text


def test_no_unit_flag_installs_nothing(tmp_path):
    assert setup_cmd.main(_args(tmp_path, "--no-unit")) == 0
    assert not (tmp_path / "units").exists()


def test_claude_missing_stops_before_writing_anything(tmp_path, capsys):
    rc = setup_cmd.main(["--non-interactive", "--env-file", str(tmp_path / ".env"), "--claude-bin", str(tmp_path / "nope"),
                         "--workdir", str(tmp_path)])
    assert rc == 2 and "install Claude Code" in capsys.readouterr().err and not (tmp_path / ".env").exists()
    assert setup_cmd.main(["--non-interactive", "--env-file", str(tmp_path / ".env"), "--claude-bin", str(tmp_path / "nope"),
                           "--skip-claude-check", "--no-unit", "--workdir", str(tmp_path)]) == 0


def test_claude_not_signed_in_is_reported_and_not_fatal(tmp_path, capsys):
    claude = _fake_claude(tmp_path, '{"loggedIn": false}', rc=1)
    assert setup_cmd.main(_args(tmp_path, "--no-unit", claude=claude)) == 0
    out = capsys.readouterr().out
    assert "not signed in" in out and "Run `claude` once" in out


@pytest.mark.parametrize("auth_json,state", [('{"loggedIn": true}', "ok"), ('{"loggedIn": false}', "not_signed_in"),
                                              ("not json at all", "unknown"), ("{}", "unknown")])
def test_check_claude_states(tmp_path, auth_json, state):
    assert setup_cmd.check_claude(_fake_claude(tmp_path, auth_json))[0] == state
    assert setup_cmd.check_claude(str(tmp_path / "missing"))[0] == "not_installed"


def test_check_claude_never_echoes_account_details(tmp_path):
    rich = '{"loggedIn": true, "email": "someone@example.com", "orgName": "Some Org"}'
    state, msg = setup_cmd.check_claude(_fake_claude(tmp_path, rich))
    assert state == "ok" and "example.com" not in msg and "Some Org" not in msg


def test_api_key_choice_writes_the_key_privately_and_never_prints_it(tmp_path, capsys):
    rc = setup_cmd.main(_args(tmp_path, "--auth", "api-key", "--api-key", "sk-ant-abc123secret", "--no-unit"))
    captured = capsys.readouterr()
    env = tmp_path / "srv" / ".env"
    assert rc == 0 and stat.S_IMODE(env.stat().st_mode) == 0o600
    assert config.load(env).api_key == "sk-ant-abc123secret"
    assert "sk-ant-abc123secret" not in captured.out + captured.err


def test_api_key_from_the_shell_and_the_missing_key_error(tmp_path, monkeypatch, capsys):
    monkeypatch.delenv("ANTHROPIC_API_KEY", raising=False)
    assert setup_cmd.main(_args(tmp_path, "--auth", "api-key", "--no-unit")) == 2
    assert "needs --api-key" in capsys.readouterr().err
    monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-ant-from-shell")
    assert setup_cmd.main(_args(tmp_path, "--auth", "api-key", "--no-unit")) == 0
    assert config.load(tmp_path / "srv" / ".env").api_key == "sk-ant-from-shell"


def test_subscription_choice_leaves_the_key_out_even_with_one_in_the_shell(tmp_path, monkeypatch):
    monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-ant-from-shell")
    assert setup_cmd.main(_args(tmp_path, "--no-unit")) == 0
    assert "ANTHROPIC_API_KEY" not in (tmp_path / "srv" / ".env").read_text()


def test_invalid_answers_are_refused_before_anything_is_written(tmp_path, capsys):
    env = tmp_path / "srv" / ".env"
    assert setup_cmd.main(_args(tmp_path, "--no-unit", "--port", "99999")) == 2
    assert "valid config" in capsys.readouterr().err and not env.exists()


def test_interactive_run_with_scripted_answers(tmp_path, monkeypatch, capsys):
    answers = iter([
        "100.64.0.7",     # address
        "8200",           # port
        "",               # token: Enter makes a random one
        str(tmp_path),    # folder
        "Alex",           # name
        "",               # notes folder: skip
        "y",              # confirm gate
        "n",              # install the unit
    ])
    monkeypatch.setattr("builtins.input", lambda prompt="": next(answers))
    rc = setup_cmd.main(["--env-file", str(tmp_path / ".env"), "--claude-bin", _fake_claude(tmp_path)])
    cfg = config.load(tmp_path / ".env")
    assert rc == 0 and (cfg.bind, cfg.port, cfg.user_name, cfg.confirm_gate) == ("100.64.0.7", 8200, "Alex", True)
    assert len(cfg.token) >= 32 and not (tmp_path / ".config").exists()
    assert "Server address: 100.64.0.7:8200" in capsys.readouterr().out


def test_loopback_bind_and_no_token_are_called_out(tmp_path, capsys):
    assert setup_cmd.main(_args(tmp_path, "--no-unit", "--bind", "127.0.0.1", "--no-token")) == 0
    out = capsys.readouterr().out
    assert "reachable only from this machine" in out and "no token" in out and "Token:          (none)" in out


def test_setup_runs_from_the_module_entry_point(tmp_path):
    r = subprocess.run([sys.executable, "-m", "wakelark_bridge", "setup", *_args(tmp_path, "--no-unit", "--bind", "100.64.0.9")],
                       cwd=SERVER_DIR, capture_output=True, text=True, timeout=60, stdin=subprocess.DEVNULL)
    assert r.returncode == 0 and "Wrote" in r.stdout
    check = subprocess.run([sys.executable, "-m", "wakelark_bridge", "--env-file", str(tmp_path / "srv" / ".env"), "--check"],
                           cwd=SERVER_DIR, capture_output=True, text=True, timeout=60)
    assert check.returncode == 0 and "config ok" in check.stdout


def test_env_example_and_setup_output_agree_on_every_key(tmp_path):
    '''Whatever setup can write, the config loader must know: setup cannot invent a key.'''
    assert setup_cmd.main(_args(tmp_path, "--no-unit", "--auth", "api-key", "--api-key", "sk-x", "--notes-dir", str(tmp_path),
                                "--user-name", "A", "--model", "sonnet", "--look-model", "haiku", "--confirm-gate")) == 0
    written = config.parse_env((tmp_path / "srv" / ".env").read_text())
    assert set(written) <= set(config.KNOWN)


def _systemctl_run(monkeypatch, fail):
    real = subprocess.run
    seen = []

    def run(cmd, *a, **kw):
        if cmd[0] != "systemctl":
            return real(cmd, *a, **kw)
        seen.append((cmd, kw.get("timeout")))
        return fail(cmd)
    monkeypatch.setattr(setup_cmd.subprocess, "run", run)
    return seen


def test_a_start_that_hangs_is_cut_off_and_setup_reports_failure(tmp_path, capsys, monkeypatch):
    def hang(cmd):
        raise subprocess.TimeoutExpired(cmd, 60)
    seen = _systemctl_run(monkeypatch, hang)
    assert setup_cmd.main(_args(tmp_path, "--bind", "100.64.0.9", "--enable")) == 1
    out = capsys.readouterr().out
    assert all(t == 60 for _, t in seen) and "did not finish in 60 seconds" in out
    assert "journalctl --user -u wakelark-bridge" in out and "Server address: 100.64.0.9" in out


def test_a_start_that_fails_prints_the_manual_hint_and_returns_1(tmp_path, capsys, monkeypatch):
    _systemctl_run(monkeypatch, lambda cmd: subprocess.CompletedProcess(cmd, 1, "", "unit failed"))
    assert setup_cmd.main(_args(tmp_path, "--bind", "100.64.0.9", "--enable")) == 1
    assert "journalctl --user -u wakelark-bridge" in capsys.readouterr().out


def test_a_start_that_works_returns_0(tmp_path, capsys, monkeypatch):
    _systemctl_run(monkeypatch, lambda cmd: subprocess.CompletedProcess(cmd, 0, "", ""))
    assert setup_cmd.main(_args(tmp_path, "--bind", "100.64.0.9", "--enable")) == 0
    assert "Enabled and started" in capsys.readouterr().out
