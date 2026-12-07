"""
One token per phone. It solves two problems: an alert went only to whichever phone fetched it first (acks were
shared), and the bridge had no auth at all. A token also stops others from using someone else's assistant.

    python3 -m wakelark_bridge phone add <name>      prints a new token once; only its hash is kept
    python3 -m wakelark_bridge phone list            names, created, last seen
    python3 -m wakelark_bridge phone revoke <name>   that phone is refused from its next request

The token goes into the app's Settings, Assistant, "API token (optional)". The store is <log_dir>/phones.json, mode
0600. WAKELARK_REQUIRE_TOKEN=on refuses a request without a known token (bridge.caller), except from this machine.
"""
import contextlib
import fcntl
import hashlib
import hmac
import json
import os
import re
import secrets
import sys
import tempfile
import threading
import time
from pathlib import Path

NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$")
RESERVED = ("shared", "local")  # bridge.caller's names for WAKELARK_TOKEN and this machine: their alert acks are kept apart
SEEN_EVERY_S = 60  # last_seen is written at most once a minute per phone
_GUARD = threading.Lock()
_seen: dict[str, float] = {}


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def load(path: Path, strict: bool = False) -> dict:
    """The store; {} when missing. strict (add, revoke): a file that is there but unreadable raises, so it is never overwritten with one phone."""
    try:
        d = json.loads(path.read_text())
    except FileNotFoundError:
        return {}
    except (OSError, ValueError):
        if strict:
            raise ValueError(f"{path} is unreadable; fix or remove it first") from None
        return {}
    if not isinstance(d, dict):
        if strict:
            raise ValueError(f"{path} is not a phone list; fix or remove it first")
        return {}
    return d


@contextlib.contextmanager
def _locked(path: Path):
    """The phone CLI and the bridge are two processes: a file lock around every read-modify-write, so a revoke is never undone."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with _GUARD, open(path.with_suffix(".lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def _save(path: Path, d: dict) -> None:
    fd, tmp = tempfile.mkstemp(dir=path.parent, suffix=".tmp")  # mode 0600, a name no other writer shares
    with os.fdopen(fd, "w") as f:
        json.dump(d, f, indent=1)
    os.replace(tmp, path)


def add(path: Path, name: str, now: float | None = None) -> str:
    if not NAME_RE.match(name) or name in RESERVED:
        raise ValueError("a name is 1 to 32 letters, digits, dot, dash or underscore, and not shared or local")
    token = secrets.token_urlsafe(24)
    with _locked(path):
        d = load(path, strict=True)
        if name in d:
            raise ValueError(f"{name} already has a token; revoke it first")
        d[name] = {"hash": _hash(token), "created": int(now or time.time()), "last_seen": None}
        _save(path, d)
    return token


def revoke(path: Path, name: str) -> bool:
    with _locked(path):
        d = load(path, strict=True)
        if d.pop(name, None) is None:
            return False
        _save(path, d)
    return True


def identify(path: Path, token: str) -> str | None:
    """The phone holding `token`, or None. Constant-time per entry."""
    if not token:
        return None
    h = _hash(token).encode()
    found = None
    for name, rec in load(path).items():
        if isinstance(rec, dict) and hmac.compare_digest(h, str(rec.get("hash", "")).encode()):
            found = name
    return found


def touch(path: Path, name: str, now: float | None = None) -> None:
    now = now or time.time()
    if now - _seen.get(name, 0) < SEEN_EVERY_S:
        return
    _seen[name] = now
    with _locked(path):
        d = load(path)
        if name in d:
            d[name]["last_seen"] = int(now)
            _save(path, d)


def main(argv: list[str], path: Path, enforced: bool = True) -> int:
    """enforced: the bridge refuses unknown tokens (WAKELARK_REQUIRE_TOKEN or WAKELARK_TOKEN); without it a revoke is only recorded."""
    def when(t):
        return time.strftime("%Y-%m-%d %H:%M", time.localtime(t)) if t else "never"
    if argv[:1] == ["add"] and len(argv) == 2:
        try:
            token = add(path, argv[1])
        except ValueError as e:
            print(e, file=sys.stderr)
            return 2
        print(f"Token for {argv[1]} (shown once; enter it in the app's Settings, Assistant, API token):\n{token}")
        return 0
    if argv[:1] == ["list"] and len(argv) == 1:
        d = load(path)
        for name, rec in sorted(d.items()):
            print(f"{name}: created {when(rec.get('created'))}, last seen {when(rec.get('last_seen'))}")
        if not d:
            print("no phones have a token yet")
        return 0
    if argv[:1] == ["revoke"] and len(argv) == 2:
        try:
            ok = revoke(path, argv[1])
        except ValueError as e:
            print(e, file=sys.stderr)
            return 2
        print(f"{argv[1]} revoked" if ok else f"no phone named {argv[1]}", file=sys.stdout if ok else sys.stderr)
        if ok and not enforced:
            print("Not enforced yet: the bridge still serves requests without a known token until WAKELARK_REQUIRE_TOKEN=on.", file=sys.stderr)
        return 0 if ok else 1
    print("usage: python3 -m wakelark_bridge phone add <name> | list | revoke <name>", file=sys.stderr)
    return 2
