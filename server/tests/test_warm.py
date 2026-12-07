import json

import pytest

from conftest import SID


class FakeProc:
    pid = 4242

    def __init__(self):
        self.dead = False

    def poll(self):
        return 1 if self.dead else None

    def terminate(self):
        self.dead = True

    def wait(self, timeout=None):
        return 1


@pytest.fixture
def spawned(br, monkeypatch):
    '''Session._spawn replaced by a stub that records the session; no process starts.'''
    calls = []

    def spawn(self):
        self.proc = FakeProc()
        self.resume = True
        calls.append(self.id)
    monkeypatch.setattr(br.Session, "_spawn", spawn)
    monkeypatch.setattr(br, "WARM_SEEN", {})
    monkeypatch.setattr(br, "SPARE", {"sess": None})
    return calls


def test_rate_limit_is_one_per_minute_per_client(br, spawned):
    assert br.warm_allowed("a", now=1000.0)
    assert not br.warm_allowed("a", now=1030.0)
    assert br.warm_allowed("b", now=1030.0)
    assert br.warm_allowed("a", now=1060.0)


def test_known_session_is_started_then_touched(br, spawned, known_session):
    assert br.warm_session(SID, "c", now=1000.0) == {"ok": True, "state": "started"}
    assert spawned == [SID]
    assert br.SESSIONS[SID].alive()
    assert br.warm_session(SID, "c", now=1010.0) == {"ok": True, "state": "recent"}
    assert br.warm_session(SID, "c", now=1100.0) == {"ok": True, "state": "running"}
    assert spawned == [SID]  # a running process is not spawned again


def test_running_session_gets_its_idle_clock_reset(br, spawned, known_session):
    br.warm_session(SID, "c", now=1000.0)
    br.SESSIONS[SID].last_used = 1.0
    br.warm_session(SID, "c", now=1100.0)
    assert br.SESSIONS[SID].last_used > 1000.0


def test_busy_session_is_left_alone(br, spawned, known_session):
    sess = br.get_session(SID)
    with sess.lock:
        assert br.warm_session(SID, "c", now=1000.0)["state"] == "busy"
    assert spawned == []


def test_no_history_spawns_a_spare_that_the_next_new_conversation_adopts(br, spawned):
    out = br.warm_session(None, "c", now=1000.0)
    assert out == {"ok": True, "state": "spare"}
    spare_id = spawned[0]
    sess = br.get_session(None)
    assert sess.id == spare_id
    assert br.load_sessions()[spare_id]["turns"] == 0
    assert br.SPARE["sess"] is None
    assert br.get_session(None).id != spare_id  # taken once


def test_unknown_id_is_treated_as_no_history(br, spawned):
    assert br.warm_session("33333333-2222-4333-8444-555555555555", "c", now=1000.0)["state"] == "spare"


def test_dead_spare_is_not_adopted(br, spawned):
    br.warm_session(None, "c", now=1000.0)
    br.SPARE["sess"].proc.dead = True
    assert br.get_session(None).id != spawned[0]


def test_failed_spawn_reports_failure_without_raising(br, monkeypatch):
    monkeypatch.setattr(br, "WARM_SEEN", {})
    monkeypatch.setattr(br, "SPARE", {"sess": None})

    def boom(self):
        raise FileNotFoundError("claude")
    monkeypatch.setattr(br.Session, "_spawn", boom)
    assert br.warm_session(None, "c", now=1000.0) == {"ok": False, "state": "failed"}


def test_http_route_needs_the_token_and_answers(br, spawned, server):
    br.configure(__import__("dataclasses").replace(br.CFG, token="sekret"))
    code, _, _ = server.request("POST", "/v1/warm", {})
    assert code == 401
    code, raw, _ = server.request("POST", "/v1/warm", {}, {"Authorization": "Bearer sekret"})
    assert code == 200
    assert json.loads(raw)["state"] == "spare"
    code, raw, _ = server.request("POST", "/v1/warm", {}, {"Authorization": "Bearer sekret"})
    assert json.loads(raw)["state"] == "recent"
