import http.client
import json
import sys
import threading
from dataclasses import replace
from http.server import ThreadingHTTPServer
from pathlib import Path

import pytest

SERVER_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SERVER_DIR))

from wakelark_bridge import bridge, config  # noqa: E402

SID = "11111111-2222-4333-8444-555555555555"


@pytest.fixture
def br(tmp_path, monkeypatch):
    '''The bridge module configured with every path in a temp folder and no sessions in memory.'''
    cfg = replace(config.Config(), log_dir=tmp_path / "logs", workdir=tmp_path)
    bridge.configure(cfg)
    monkeypatch.setattr(bridge, "SESSIONS", {})
    monkeypatch.setattr(bridge.look, "CAMERA_NOTES", {})
    monkeypatch.setattr(bridge.log, "disabled", True)
    return bridge


def take(br, session_id, now=None):
    '''What a delivered turn does: peek the note, then mark it seen. Returns (note, count).'''
    note, n, mark = br.inbox_peek(session_id, now=now)
    if mark is not None:
        br.inbox_mark_seen(session_id, mark)
    return note, n


def reconfigure(br, **kw):
    br.configure(replace(br.CFG, **kw))


@pytest.fixture
def known_session(br):
    '''A session id the bridge created earlier (it is in sessions.json).'''
    br.save_sessions({SID: {"created": "x", "turns": 0}})
    return SID


@pytest.fixture
def stub_turns(br, monkeypatch):
    '''Session.run_turn replaced by a stub that records each turn; nothing is spawned.'''
    class Turns(list):
        stub = None
    turns = Turns()

    def run_turn(self, text, emit, images=None):
        turns.append({"text": text, "name": self.assistant_name, "images": images})
        reply = getattr(run_turn, "reply", "Done.")
        if isinstance(reply, BaseException):
            raise reply
        emit(reply)
        return {"reply": reply, "tools": [], "tool_inputs": [], "result": {"usage": {"input_tokens": 1}}}
    monkeypatch.setattr(br.Session, "run_turn", run_turn)
    monkeypatch.setattr(br.Session, "alive", lambda self: True)
    turns.stub = run_turn
    return turns


class Client:
    def __init__(self, port):
        self.port = port

    def request(self, method, path, body=None, headers=None, raw=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        data = raw if raw is not None else (json.dumps(body) if body is not None else None)
        c.request(method, path, data, {"Content-Type": "application/json", **(headers or {})})
        r = c.getresponse()
        out = r.status, r.read(), dict(r.getheaders())
        c.close()
        return out


@pytest.fixture
def server(br):
    srv = ThreadingHTTPServer(("127.0.0.1", 0), br.Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield Client(srv.server_address[1])
    srv.shutdown()
    srv.server_close()


def sse_events(raw: bytes) -> list[tuple[str, dict]]:
    out = []
    for block in raw.decode().split("\n\n"):
        lines = dict(line.split(": ", 1) for line in block.splitlines() if ": " in line)
        if "event" in lines:
            out.append((lines["event"], json.loads(lines["data"])))
    return out
