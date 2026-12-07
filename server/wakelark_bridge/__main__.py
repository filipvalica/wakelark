"""
Run the bridge:  python3 -m wakelark_bridge [--env-file .env] [--check]
One-time setup:  python3 -m wakelark_bridge setup

--check validates the config and exits, for setup and for the systemd unit's ExecStartPre.
"""
import sys

# Before any other import: on an older Python the modules below fail with a traceback that does
# not say why. Debian 11 and Ubuntu 22.04 ship 3.9 and 3.10.
if sys.version_info < (3, 11):
    print(f"wakelark_bridge needs Python 3.11 or later (found {sys.version_info.major}.{sys.version_info.minor}). "
          "Install a newer Python and run the bridge with it, for example: python3.12 -m wakelark_bridge",
          file=sys.stderr)
    raise SystemExit(2)

import argparse  # noqa: E402

from . import config  # noqa: E402


def _get(argv: list[str]) -> int:
    from pathlib import Path
    from . import phoneget
    ap = argparse.ArgumentParser(prog="wakelark_bridge get", description="Read what the phone shared: " + ", ".join(phoneget.GROUPS))
    ap.add_argument("--phone", default="", help="a phone's name (python3 -m wakelark_bridge phone list); empty is the single shared state")
    ap.add_argument("--log-dir", help="the bridge's log folder (default: from the .env file)")
    ap.add_argument("--alerts", help="the alerts outbox file (default: from the .env file)")
    ap.add_argument("--env-file", default=str(config.DEFAULT_ENV))
    ap.add_argument("group")
    ap.add_argument("words", nargs="*")
    args = ap.parse_args(argv)
    log_dir, alerts_file = args.log_dir, args.alerts
    if not log_dir:
        try:
            cfg = config.load(args.env_file)
        except config.ConfigError as e:
            print(f"config error: {e}", file=sys.stderr)
            return 2
        log_dir, alerts_file = cfg.log_dir, alerts_file or cfg.alerts_file
    print(phoneget.get_text(args.group, " ".join(args.words), args.phone, Path(log_dir), Path(alerts_file) if alerts_file else None))
    return 0 if args.group in phoneget.GROUPS else 2


def main(argv=None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    if argv and argv[0] == "setup":
        from . import setup_cmd
        return setup_cmd.main(argv[1:])
    if argv and argv[0] == "phone":  # phone [--env-file F] add <name> | list | revoke <name>
        from . import phones
        rest, env = argv[1:], str(config.DEFAULT_ENV)
        if rest[:1] == ["--env-file"] and len(rest) > 1:
            env, rest = rest[1], rest[2:]
        cfg = config.load(env)
        return phones.main(rest, cfg.log_dir / "phones.json", enforced=cfg.require_token or bool(cfg.token))
    if argv and argv[0] == "get":  # get [--env-file F | --log-dir D [--alerts F]] [--phone NAME] <group> [words]
        return _get(argv[1:])
    ap = argparse.ArgumentParser(prog="wakelark_bridge", description="Voice app bridge to Claude Code",
                                 epilog="First time? Run: python3 -m wakelark_bridge setup")
    ap.add_argument("--env-file", default=str(config.DEFAULT_ENV), help="path to the .env file (default: server/.env)")
    ap.add_argument("--check", action="store_true", help="validate the config and exit")
    args = ap.parse_args(argv)
    try:
        cfg = config.load(args.env_file)
    except config.ConfigError as e:
        print(f"config error: {e}", file=sys.stderr)
        return 2
    problems = config.check(cfg)
    for p in problems:
        print(f"config problem: {p}", file=sys.stderr)
    for w in config.warnings(cfg):
        print(f"config warning: {w}", file=sys.stderr)
    if problems:
        return 2
    if args.check:
        print(f"config ok: {cfg.bind}:{cfg.port}, workdir {cfg.workdir}, model {cfg.model}, "
              f"token {'set' if cfg.token else 'none'}, claude auth: {cfg.auth_mode}")
        return 0
    from . import bridge
    server = bridge.serve(cfg)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
