"""One token per phone (v0.75): every phone gets every alert, rig items stay with the rig, and a strange phone is refused."""
import json
import time

import pytest

from conftest import reconfigure
from test_alerts import line, question, on  # noqa: F401  (fixture)
from wakelark_bridge import phones


def test_a_token_is_printed_once_kept_as_a_hash_and_revoked_by_name(tmp_path):
    f = tmp_path / "phones.json"
    tok = phones.add(f, "s23")
    assert tok not in f.read_text() and phones.identify(f, tok) == "s23"
    assert (f.stat().st_mode & 0o777) == 0o600
    with pytest.raises(ValueError):
        phones.add(f, "s23")
    with pytest.raises(ValueError):
        phones.add(f, "bad name")
    assert phones.identify(f, tok + "x") is None and phones.identify(f, "") is None
    assert phones.revoke(f, "s23") and phones.identify(f, tok) is None and not phones.revoke(f, "s23")


def test_who_is_asking_and_who_is_refused(br):
    s23 = phones.add(br.PHONES_FILE, "s23")
    assert br.caller(f"Bearer {s23}") == "s23"
    assert br.caller(None) == "" and br.caller("Bearer unknown") == ""   # nothing required yet: today's phones keep working
    reconfigure(br, require_token=True)
    assert br.caller(f"Bearer {s23}", client_ip="100.64.0.9") == "s23"
    assert br.caller(None, client_ip="100.64.0.9") is None and br.caller("Bearer unknown", client_ip="100.64.0.9") is None
    assert br.caller(None, client_ip="127.0.0.1") == "local"               # this machine's own scripts
    phones.revoke(br.PHONES_FILE, "s23")
    assert br.caller(f"Bearer {s23}", client_ip="100.64.0.9") is None


def test_every_phone_gets_every_alert_and_the_first_phone_keeps_what_was_confirmed(br, server, on):  # noqa: F811
    now = int(time.time())
    line(on / "outbox.jsonl", "old", now - 120)
    server.request("POST", "/v1/alerts/ack", {"ids": ["old"]})          # confirmed before any phone had a token
    line(on / "outbox.jsonl", "a1", now - 60)
    s23, pixel = (phones.add(br.PHONES_FILE, n) for n in ("s23", "pixel"))

    def got(tok):
        return [a["id"] for a in json.loads(server.request("GET", "/v1/alerts?wait=0", headers={"Authorization": f"Bearer {tok}"})[1])["alerts"]]
    assert got(s23) == ["a1"] and got(pixel) == ["a1"]
    server.request("POST", "/v1/alerts/ack", {"ids": ["a1"]}, {"Authorization": f"Bearer {pixel}"})
    assert got(pixel) == [] and got(s23) == ["a1"]                      # the Pixel's ack is its own (bug 2026-11-22 19:50)


def test_a_rig_question_reaches_only_the_rig_and_the_rig_sees_nothing_else(br, server, on):  # noqa: F811
    line(on / "outbox.jsonl", "owner", int(time.time()) - 60)
    question(on, "rigq", test_run="r1")
    question(on, "ownerq")
    rig = {"x-test-run": "r1"}
    ids = lambda h=None: [a["id"] for a in json.loads(server.request("GET", "/v1/alerts?wait=0", headers=h)[1])["alerts"]]
    assert ids(rig) == ["q-rigq"]
    assert sorted(ids()) == ["owner", "q-ownerq"]
    assert ids({"x-test-run": "r2"}) == []
    aid = json.loads(server.request("POST", "/v1/alerts/post", {"text": "Rig alert: backup failed"}, rig)[1])["id"]
    assert f"{aid}" in ids(rig) and aid not in ids()


def test_reserved_names_and_an_unreadable_store_are_refused_not_overwritten(tmp_path, capsys):
    f = tmp_path / "phones.json"
    for bad in ("shared", "local"):
        with pytest.raises(ValueError):
            phones.add(f, bad)
    f.write_text("{not json")
    with pytest.raises(ValueError):
        phones.add(f, "s23")
    assert f.read_text() == "{not json"                     # never replaced by a file holding one phone
    f.unlink()
    phones.add(f, "s23")
    assert phones.main(["revoke", "s23"], f, enforced=False) == 0
    assert "Not enforced yet" in capsys.readouterr().err
