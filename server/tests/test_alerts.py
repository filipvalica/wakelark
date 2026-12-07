"""Alerts for the phone: the outbox, questions with buttons, the long poll, acks and the finding filter."""
import json
import time
from datetime import datetime

import pytest

from conftest import reconfigure
from wakelark_bridge import alerts


@pytest.fixture
def on(br, tmp_path):
    reconfigure(br, alerts_file=tmp_path / "outbox.jsonl", questions_dir=tmp_path / "questions", alerts_failures_only=True)
    (tmp_path / "questions").mkdir()
    return tmp_path


def test_without_the_failure_filter_every_alert_is_served(br, tmp_path):
    reconfigure(br, alerts_file=tmp_path / "outbox.jsonl", questions_dir=None)
    now = int(time.time())
    line(tmp_path / "outbox.jsonl", "a1", now - 60, "Backup failed")
    line(tmp_path / "outbox.jsonl", "a2", now - 30, "Claude needs your permission to use Bash\nsecond line")
    assert [(a["id"], a["text"]) for a in alerts.pending(now)] == [("a1", "Backup failed"), ("a2", "Claude needs your permission to use Bash\nsecond line")]


def line(path, aid, ts, text="Backup failed", held=False):
    with open(path, "a") as f:
        f.write(json.dumps({"id": aid, "ts": ts, "source": "backup.sh", "held": held, "text": text}) + "\n")


def question(on, qid, **kw):
    r = {"qid": qid, "created": int(time.time()), "expires_at": int(time.time()) + 3600, "deliver_after": None,
         "text": "Apply 2 fixes?", "options": [{"label": "Apply", "value": "apply"}, {"label": "Skip", "value": "skip"}],
         "answer": None, "state": "sent", "source": "voice-review.py", **kw}
    (on / "questions" / f"{qid}.json").write_text(json.dumps(r))


def ts(h, m=0, day=17):
    return int(datetime(2026, 11, day, h, m).timestamp())


def test_off_by_default(br, server):
    status, raw, _ = server.request("GET", "/v1/alerts?wait=0")
    assert status == 200 and json.loads(raw) == {"enabled": False, "alerts": []}


def test_a_confirmed_alert_is_not_served_again(br, server, on):
    now = int(time.time())
    line(on / "outbox.jsonl", "a1", now - 60)
    line(on / "outbox.jsonl", "a2", now - 30, "Disk 90% full")
    got = json.loads(server.request("GET", "/v1/alerts?wait=0")[1])["alerts"]
    assert [a["id"] for a in got] == ["a1", "a2"] and got[1]["text"] == "Disk 90% full"
    server.request("POST", "/v1/alerts/ack", {"ids": ["a1"]})
    assert [a["id"] for a in json.loads(server.request("GET", "/v1/alerts?wait=0")[1])["alerts"]] == ["a2"]


def test_held_alerts_wait_for_eight_in_the_morning(on):
    line(on / "outbox.jsonl", "night", ts(2, 30), held=True)
    line(on / "outbox.jsonl", "day", ts(14), held=False)
    assert [a["id"] for a in alerts.pending(ts(7, 59))] == []
    assert [a["id"] for a in alerts.pending(ts(8, 0))] == ["night"]
    assert alerts.pending(ts(8, 0))[0]["ts"] == ts(8, 0)
    assert alerts.release_at(ts(23, 10)) == ts(8, 0, day=18)


def test_old_alerts_and_bad_lines_are_skipped(on):
    now = int(time.time())
    (on / "outbox.jsonl").write_text("not json\n{\"id\": \"x\"}\n")
    line(on / "outbox.jsonl", "old", now - 2 * 86400)
    line(on / "outbox.jsonl", "new", now)
    assert [a["id"] for a in alerts.pending(now)] == ["new"]


def test_the_long_poll_returns_as_soon_as_an_alert_arrives(on):
    clock = [float(time.time())]
    start = clock[0]
    def sleep(s):
        clock[0] += s
        if clock[0] >= start + 4:
            line(on / "outbox.jsonl", "late", int(time.time()))
    got = alerts.wait(50, now_fn=lambda: clock[0], sleep=sleep)
    assert [a["id"] for a in got] == ["late"] and clock[0] < start + 10


def test_questions_are_served_with_their_buttons_and_the_first_answer_wins(br, server, on):
    question(on, "q1")
    question(on, "later", deliver_after=int(time.time()) + 3600)
    question(on, "gone", expires_at=int(time.time()) - 1)
    got = json.loads(server.request("GET", "/v1/alerts?wait=0")[1])["alerts"]
    assert [(a["id"], a["options"]) for a in got] == [("q-q1", ["Apply", "Skip"])]
    r = json.loads(server.request("POST", "/v1/alerts/answer", {"qid": "q1", "index": 1})[1])
    assert r == {"status": "ok", "label": "Skip"}
    saved = json.loads((on / "questions" / "q1.json").read_text())
    assert saved["answer"]["value"] == "skip" and saved["answer"]["via"] == "phone" and saved["state"] == "answered"
    again = json.loads(server.request("POST", "/v1/alerts/answer", {"qid": "q1", "index": 0})[1])
    assert again == {"status": "duplicate", "label": "Skip"}
    assert json.loads((on / "questions" / "q1.json").read_text())["answer"]["value"] == "skip"
    assert json.loads(server.request("GET", "/v1/alerts?wait=0")[1])["alerts"] == []   # answered is not served


def test_answers_that_cannot_apply(on):
    question(on, "q2", expires_at=int(time.time()) - 1)
    assert alerts.answer("q2", 0)[0] == "expired"
    assert alerts.answer("nope", 0)[0] == "unknown"
    assert alerts.answer("../q2", 0)[0] == "unknown"
    question(on, "q3")
    assert alerts.answer("q3", 5)[0] == "unknown"


def test_other_machines_can_post_an_alert(br, server, on):
    r = json.loads(server.request("POST", "/v1/alerts/post", {"text": "UPS on battery", "source": "corsair-ups"})[1])
    assert r["ok"]
    got = json.loads(server.request("GET", "/v1/alerts?wait=0")[1])["alerts"]
    assert got[0]["text"] == "UPS on battery" and got[0]["source"] == "corsair-ups"
    assert server.request("POST", "/v1/alerts/post", {"text": " "})[0] == 400


def test_a_question_older_than_a_day_is_not_served(on):
    question(on, "stale", created=int(time.time()) - 2 * 86400, expires_at=int(time.time()) + 3600)
    assert alerts.pending() == []


def test_a_digest_alert_written_in_the_day_is_served_all_next_day(on):
    # held at 09:00 on the 17th: shown from 08:00 on the 18th, and still served that afternoon
    line(on / "outbox.jsonl", "d1", ts(9), held=True)
    assert [a["id"] for a in alerts.pending(ts(7, 59, day=18))] == []
    assert [a["id"] for a in alerts.pending(ts(15, day=18))] == ["d1"]
    assert [a["id"] for a in alerts.pending(ts(9, day=19))] == []


def test_a_malformed_question_or_alert_line_does_not_break_the_poll(on):
    now = int(time.time())
    question(on, "bad1", expires_at="soon")
    question(on, "bad2", deliver_after="x")
    line(on / "outbox.jsonl", "huge", 10 ** 18, held=True)
    line(on / "outbox.jsonl", "ok", now - 30)
    question(on, "good")
    assert {a["id"] for a in alerts.pending(now)} == {"ok", "q-good"}


def test_a_malformed_question_file_is_named_in_the_log_once_not_on_every_poll(on, monkeypatch):
    import logging
    monkeypatch.setattr(alerts.log, "disabled", False)
    monkeypatch.setattr(alerts.log, "level", logging.WARNING)
    seen = []
    h = logging.Handler(); h.emit = lambda r: seen.append(r.getMessage())
    alerts.log.addHandler(h)
    try:
        alerts._warned_bad_questions.clear()
        question(on, "bad3", expires_at="soon")
        alerts.pending(); alerts.pending(); alerts.pending()
    finally:
        alerts.log.removeHandler(h)
    assert sum("malformed question file" in m for m in seen) == 1


@pytest.mark.parametrize("source,text,want", [
    ("overnight-runner.py", "Overnight blocked: t1 not launched (rc=3; 3 = session cap). Retries hourly.", "Overnight blocked: t1 not launched (rc=3; 3 = session cap). Retries hourly."),
    ("backup.sh", "Backup failed: disk full\ntraceback line\nmore", "Backup failed: disk full"),
    ("cron-runner.sh", "[SCRIPT_ERROR] morning-maintenance.sh: exit 1", "[SCRIPT_ERROR] morning-maintenance.sh: exit 1"),
    ("corsair-ups", "Test from the Corsair UPS alert path", "Test from the Corsair UPS alert path"),
    ("upssched-cmd-beelink", "Power restored", "Power restored"),
    ("answer", "No sessions came back this time", "No sessions came back this time"),
    ("overnight-runner.py", "Overnight: t236: attack pass clean, task closed (checker pass, 76 tests green)", None),
    ("overnight-runner.py", "t12 checker failed 2 tests, 76 tests green", None),
    ("vault_qa.py", "Vault QA: 0 duplicates, 1 contradictions (LinkedIn scour failure/success rate)", None),
    ("notify-telegram.py", "Kids club: Rewind Registration", None),
    ("fd_postings_scan.py", "FD scan: Propel, Inc: Forward Deployed Product Manager (76)", None),
    ("morning.sh", "Cron job ran", None),
    ("morning.sh", "  \n ", None),
])
def test_the_phone_reads_failure_findings_only(source, text, want):
    assert alerts.finding(source, text) == want


def test_served_alerts_are_filtered_and_whole_and_the_outbox_keeps_everything(on):
    now = int(time.time())
    for aid, src, text in (("a", "x.sh", "Sync failed: rclone exit 2\nlog tail"), ("b", "overnight-runner.py", "Overnight: t1 closed, 5 tests green"), ("c", "corsair-ups", "On battery")):
        with open(on / "outbox.jsonl", "a") as f:
            f.write(json.dumps({"id": aid, "ts": now, "source": src, "held": False, "text": text}) + "\n")
    got = {a["id"]: a["text"] for a in alerts.pending(now + 1)}
    assert got == {"a": "Sync failed: rclone exit 2\nlog tail", "c": "On battery"}  # filtered on line 1, sent whole
    assert len((on / "outbox.jsonl").read_text().splitlines()) == 3


@pytest.mark.parametrize("source,text,want", [
    ("cron.sh", "Nightly backup ran but failed: exit 1", "Nightly backup ran but failed: exit 1"),
    ("cron.sh", "Disk clean job crashed", "Disk clean job crashed"),
    ("backups", "Backup finished", None),
    ("groups", "Sync done", None),
    ("corsair-ups", "Power restored", "Power restored"),
])
def test_a_failure_word_beats_ran_or_clean_and_ups_is_not_a_substring(source, text, want):
    assert alerts.finding(source, text) == want


def test_a_long_poll_reads_each_file_once_until_it_changes(on, monkeypatch):
    line(on / "outbox.jsonl", "seen", int(time.time()), text="ok then")  # not a failure: never served
    question(on, "q1", answer={"label": "Apply"})
    reads = {"outbox": 0, "question": 0}
    real_rows, real_load = alerts._outbox_rows, alerts._load_question
    monkeypatch.setattr(alerts, "_outbox_rows", lambda: (reads.__setitem__("outbox", reads["outbox"] + 1), real_rows())[1])
    monkeypatch.setattr(alerts, "_load_question", lambda p: (reads.__setitem__("question", reads["question"] + 1), real_load(p))[1])
    clock = [float(time.time())]
    start = clock[0]

    def sleep(s):
        clock[0] += s
        if clock[0] >= start + 6 and not (on / "late").exists():
            (on / "late").touch()
            line(on / "outbox.jsonl", "late", int(time.time()))

    got = alerts.wait(50, now_fn=lambda: clock[0], sleep=sleep)
    assert [a["id"] for a in got] == ["late"]
    assert reads == {"outbox": 2, "question": 1}  # once at the start, once after the outbox changed


def test_a_held_alert_is_still_released_by_the_clock_inside_one_poll(on):
    now = ts(23)
    line(on / "outbox.jsonl", "h", now, held=True)
    clock = [float(ts(7, 59, day=18))]
    got = alerts.wait(300, now_fn=lambda: clock[0], sleep=lambda s: clock.__setitem__(0, clock[0] + s))
    assert [a["id"] for a in got] == ["h"] and clock[0] >= ts(8, day=18)


def test_a_big_outbox_is_trimmed_of_lines_that_can_never_be_served(on, monkeypatch):
    monkeypatch.setattr(alerts, "TRIM_BYTES", 1)
    now = int(time.time())
    line(on / "outbox.jsonl", "ancient", now - 5 * 86400)
    line(on / "outbox.jsonl", "recent", now - 3600)
    (on / "outbox.jsonl").open("a").write("not json\n")
    alerts.post("Backup failed", "backup.sh")
    ids = [json.loads(l)["id"] for l in (on / "outbox.jsonl").read_text().splitlines() if l.startswith("{")]
    assert "ancient" not in ids and "recent" in ids and len(ids) == 2
    assert "not json" in (on / "outbox.jsonl").read_text()


def test_trimming_keeps_the_inode_the_bytes_and_a_line_appended_mid_trim(on, monkeypatch):
    monkeypatch.setattr(alerts, "TRIM_BYTES", 1)
    out = on / "outbox.jsonl"
    now = int(time.time())
    line(out, "ancient", now - 5 * 86400)
    with open(out, "ab") as f:
        f.write(b'{"id": "odd", "ts": %d, "text": "caf\xe9"}\n' % (now - 60))  # not valid UTF-8
    held_open = open(out, "ab")  # a script that keeps the file open
    inode = out.stat().st_ino
    alerts._trim_outbox(now)
    held_open.write(b'{"id": "late", "ts": %d, "text": "power cut"}\n' % now)
    held_open.close()
    raw = out.read_bytes()
    assert out.stat().st_ino == inode
    assert b"ancient" not in raw and b"caf\xe9" in raw and b"late" in raw


def test_a_line_appended_between_the_read_and_the_cut_survives(on, monkeypatch):
    monkeypatch.setattr(alerts, "TRIM_BYTES", 1)
    out = on / "outbox.jsonl"
    now = int(time.time())
    line(out, "ancient", now - 5 * 86400)
    line(out, "recent", now - 60)
    real_keep_json = json.loads
    fired = []

    def loads(x, *a, **k):
        if not fired:  # first judged line: another process appends now
            fired.append(1)
            with open(out, "ab") as f:
                f.write(b'{"id": "late", "ts": %d, "text": "x"}\n' % now)
        return real_keep_json(x, *a, **k)
    monkeypatch.setattr(alerts.json, "loads", loads)
    alerts._trim_outbox(now)
    monkeypatch.undo()
    ids = [json.loads(l)["id"] for l in out.read_text().splitlines()]
    assert ids == ["recent", "late"]


def test_the_answer_hook_runs_once_with_the_question_id(br, server, on, monkeypatch):
    """WAKELARK_ANSWER_HOOK: after the first answer the bridge runs `<hook> <qid>` off the request thread; a duplicate does not."""
    import threading
    hook = on / "hook.sh"
    hook.write_text(f"#!/bin/sh\necho \"$1\" >> {on / 'ran.txt'}\n")
    hook.chmod(0o755)
    reconfigure(br, alerts_file=on / "outbox.jsonl", questions_dir=on / "questions", answer_hook=str(hook))
    question(on, "q7")
    server.request("POST", "/v1/alerts/answer", {"qid": "q7", "index": 0})
    server.request("POST", "/v1/alerts/answer", {"qid": "q7", "index": 1})
    for t in threading.enumerate():
        if t.name == "answer-hook":
            t.join(10)
    assert (on / "ran.txt").read_text().split() == ["q7"]


def test_a_direct_line_passes_the_failure_filter(on):
    now = int(time.time())
    with open(on / "outbox.jsonl", "a") as f:
        f.write(json.dumps({"id": "d1", "ts": now - 30, "source": "ping", "held": False, "direct": True, "text": "The build is ready"}) + "\n")
    line(on / "outbox.jsonl", "s1", now - 20, "The build is ready")
    assert [a["id"] for a in alerts.pending(now)] == ["d1"]
