#!/usr/bin/env python3
"""
Emulator card runner: drives the steps of a card (tools/cards/<version>.yaml, format in tools/cardlib.py)
through the emulator that tools/emu-smoke.sh booted, and judges each step from the phone log.

Normally started by `tools/emu-card.sh` (which is `tools/emu-smoke.sh --card ...`); run directly only against an
emulator that is already up:

  emu_card.py run --card tools/cards/emulator.yaml --serial emulator-5570 --logcat LOGCAT.txt \
                  --stub http://127.0.0.1:PORT --out report.jsonl [--only id,id] [--bridge stub|real] [--sink NAME]
  emu_card.py plan --card tools/cards/emulator.yaml          what each rig would do with each step, no phone needed
  emu_card.py check --card tools/cards/emulator.yaml         validate the card only

How a step runs: the recognizer stand-in is set to the step's mode (ok, error5, empty); the stub bridge is told the
step's reply; the test hooks run; the phone is woken (the test hook, or the step's wake clip played into the emulator's
virtual microphone with `--sink`, so the real wake model hears it); each line of `say` goes to the open listen through the
recognizer stand-in; then the log window is judged by cardlib.evaluate until it passes or the step times out.
The report is JSON lines, one per step, then one summary line:
  {"id":..,"n":..,"rig":"emu","verdict":"pass|fail|skip","why":[..],"result":{"kind":..,"ok":..,"said":..},"seconds":..}
Exit 0 when no step failed, 1 when one did, 2 when the rig could not run.
"""
from __future__ import annotations

import argparse
import json
import re
import shlex
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import cardlib  # noqa: E402

PKG = "app.wakelark"
SETTLE_S = 1.5          # after a step first passes, wait this long so a second result line (a double answer) is still caught
POLL_S = 0.4
WAKE_HEARD = r"Keyword detected on-device|onWakeWordDetected|Wake word detected"
LISTEN_OPEN = r"onReadyForSpeech"


class AdbPhone:
    """The emulator through adb and the logcat file that tools/emu-smoke.sh keeps writing."""

    def __init__(self, adb: str, serial: str, logcat: str):
        self.adb, self.serial, self.logcat = adb, serial, Path(logcat)

    def mark(self) -> int:
        """A cursor into the logcat file: its size now. The file grows for the whole run, so lines() reads only what came after."""
        try:
            return self.logcat.stat().st_size
        except OSError:
            return 0

    def lines(self, since: int) -> list[str]:
        try:
            with self.logcat.open("rb") as f:
                f.seek(since)
                return cardlib.normalise_all(f.read().decode(errors="replace").splitlines())
        except OSError:
            return []

    def hook(self, cmd: str, **extras) -> None:
        parts = [f"am broadcast -n {PKG}/.debug.DebugHooks -a app.wakelark.debug.HOOK --es cmd {shlex.quote(cmd)}"]
        for k, v in extras.items():
            parts.append(f"--es {k} {shlex.quote(str(v))}")
        subprocess.run([self.adb, "-s", self.serial, "shell", " ".join(parts)], capture_output=True, timeout=20)

    def sleep(self, s: float) -> None:
        time.sleep(s)

    def foreground(self) -> None:
        """Back to the app's main screen: a step that opened Clock, the camera or Settings must not leave them in front of the next."""
        subprocess.run([self.adb, "-s", self.serial, "shell", "input keyevent KEYCODE_HOME; am start -n app.wakelark/.ui.MainActivity"],
                       capture_output=True, timeout=20)
        time.sleep(1.0)

    def settle(self, tries: int = 40) -> bool:
        """True once the previous turn is over (turnInFlight=false), polled through the status hook. Up to about 40 s."""
        for _ in range(tries):
            m = self.mark()
            self.hook("status")
            end = time.time() + 3
            while time.time() < end:
                st = [l for l in self.lines(m) if "DebugHook: status ok" in l]
                if st:
                    if "turnInFlight=false" in st[-1]:
                        return True
                    break
                time.sleep(0.25)
            time.sleep(1.0)
        return False


class Controls:
    """What a step needs besides the phone: the stub bridge, the virtual microphone, and which bridge is in use."""

    def __init__(self, stub_url: str | None = None, sink: str | None = None, bridge: str = "stub", play=None):
        self.stub_url, self.sink, self.bridge = stub_url, sink, bridge
        self._play = play or self._paplay

    def set_stub_rules(self, rules: list[dict]) -> None:
        if not self.stub_url:
            return
        req = urllib.request.Request(self.stub_url.rstrip("/") + "/_stub/script", json.dumps({"rules": rules}).encode(),
                                     {"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=5).read()

    def can_play(self) -> bool:
        return bool(self.sink)

    def play(self, clip: str) -> None:
        self._play(clip)

    def _paplay(self, clip: str) -> None:
        # Into the virtual microphone's null sink, never the speaker.
        r = subprocess.run(["paplay", f"--device={self.sink}", clip], capture_output=True, text=True, timeout=30)
        if r.returncode != 0:   # a missing sink must not read as the app's wake model missing the clip
            raise RuntimeError(f"paplay into {self.sink} failed: {r.stderr.strip()[-200:]}")


def wait_log(phone, regex: str, since: int, timeout: float) -> bool:
    end = time.time() + timeout
    rx = re.compile(regex)
    while True:
        if any(rx.search(l) for l in phone.lines(since)):
            return True
        if time.time() >= end:
            return False
        phone.sleep(POLL_S)


def skip_reason(step: cardlib.Step, ctl: Controls) -> str | None:
    """Why the emulator rig cannot run a step, else None. The desk rig's rule is cardlib.desk_skip_reason."""
    if step.who != "rig":
        return "needs a person (" + (step.note or "car, earbuds or a store") + ")"
    if "emu" not in step.rigs:
        return "not for the emu rig"
    if step.bridge == "real" and ctl.bridge != "real":
        return "needs the real owner bridge (run with --bridge real)"
    if step.wake not in ("yes", "no") and not ctl.can_play():
        return "needs the wake clip played into the virtual microphone (run with --sink)"
    return None


def say_text(phone, text: str, tries: int = 6) -> bool:
    for _ in range(tries):
        m = phone.mark()
        phone.hook("say", text=text)
        if wait_log(phone, r"DebugHook: say (ok|failed)", m, 4):
            if any("DebugHook: say ok" in l for l in phone.lines(m)):
                return True
        phone.sleep(1.0)
    return False


def run_step(phone, step: cardlib.Step, ctl: Controls, n: int = 0) -> dict:
    rec: dict = {"id": step.id, "n": n, "rig": "emu", "title": step.title}
    why = skip_reason(step, ctl)
    if why:
        return {**rec, "verdict": "skip", "why": [why], "seconds": 0}
    t0 = time.time()
    phone.foreground()
    if not phone.settle():   # late result lines of the previous turn would land in this step's window
        return {**rec, "verdict": "fail", "why": ["the previous turn was still in flight after 40 s (phone not settled)"],
                "seconds": round(time.time() - t0, 1)}
    since = phone.mark()
    if ctl.bridge == "stub":
        ctl.set_stub_rules([{"match": re.escape(step.say[0]), "reply": step.stub_reply}] if step.stub_reply and step.say else [])
    phone.hook("stt", mode=step.stt)
    for h in step.hooks:
        h = dict(h)
        phone.hook(h.pop("cmd"), **h)
        phone.sleep(0.5)
    failures: list[str] = []
    for i, text in enumerate(step.say):
        sent = False
        if i == 0 and step.wake != "no":
            # A conversation left open by the step before already has a listen; the test hook's wake would find it busy. Try the words first.
            if step.wake == "yes" and say_text(phone, text, tries=1):
                sent = True
            else:
                m = phone.mark()
                if step.wake == "yes":
                    phone.hook("wake")
                else:
                    try:
                        ctl.play(step.wake)
                    except RuntimeError as e:
                        failures.append(f"rig: {e}")
                        break
                    if not wait_log(phone, WAKE_HEARD, m, 10):
                        failures.append(f"the wake clip {Path(step.wake).name} was not heard (no detection line in 10 s)")
                        break
                if not wait_log(phone, LISTEN_OPEN, m, 8):
                    failures.append("no listen opened after the wake")
                    break
        if not sent and not say_text(phone, text):
            failures.append(f"could not say {text!r}: the recognizer never listened")
            break
        if i + 1 < len(step.say):
            phone.sleep(2.0)
    verdict = cardlib.Verdict(ok=not failures, failures=failures)
    if not failures:
        deadline = time.time() + step.timeout   # from when the words were sent: settling and hooks must not eat the reply's time
        passed_at = None
        while True:
            verdict = cardlib.evaluate(step, phone.lines(since))
            if verdict.ok and passed_at is None:
                passed_at = time.time()
            if not verdict.ok:
                passed_at = None
            if passed_at is not None and time.time() - passed_at >= SETTLE_S:
                break
            if time.time() >= deadline:
                break
            phone.sleep(POLL_S)
        verdict = cardlib.evaluate(step, phone.lines(since))
    if ctl.bridge == "stub":
        try:
            ctl.set_stub_rules([])
        except OSError:
            pass
    if step.stt != "ok":
        phone.hook("stt", mode="ok")
    out = {**rec, "verdict": "pass" if verdict.ok else "fail", "why": verdict.failures or failures,
           "seconds": round(time.time() - t0, 1)}
    if verdict.result_kind is not None:
        out["result"] = {"kind": verdict.result_kind, "ok": verdict.result_ok, "said": verdict.said}
    if "spoken:not-checked" in verdict.checked:
        out["unchecked"] = ["spoken (the emulator has no real voice; the desk loop checks it)"]
    return out


def run_card(phone, card: cardlib.Card, ctl: Controls, only: set | None = None, emit=None) -> list[dict]:
    records = []
    for n, step in enumerate(card.steps, 1):
        if only and step.id not in only:
            continue
        rec = run_step(phone, step, ctl, n)
        records.append(rec)
        if emit:
            emit(rec)
    return records


def summary(records: list[dict], card: cardlib.Card) -> dict:
    c = {k: sum(1 for r in records if r["verdict"] == k) for k in ("pass", "fail", "skip")}
    return {"summary": card.card, "rig": "emu", **c, "steps": len(records)}


def plan(card: cardlib.Card) -> list[str]:
    ctl = Controls(bridge="stub")
    rows = []
    for n, s in enumerate(card.steps, 1):
        emu = skip_reason(s, ctl)
        desk = cardlib.desk_skip_reason(s)
        rows.append(f"{n:>2} {s.id:<28} who={s.who:<5} emu={'run' if not emu else 'skip: ' + emu}  desk={'run' if not desk else 'skip: ' + desk}")
    return rows


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("run", "plan", "check"):
        p = sub.add_parser(name)
        p.add_argument("--card", required=True)
        if name == "run":
            p.add_argument("--adb", default=str(Path.home() / "android-sdk/platform-tools/adb"))
            p.add_argument("--serial", required=True)
            p.add_argument("--logcat", required=True)
            p.add_argument("--stub")
            p.add_argument("--sink", help="PulseAudio null sink that feeds the emulator microphone (tools/emu-smoke.sh --hostmic)")
            p.add_argument("--bridge", choices=("stub", "real"), default="stub")
            p.add_argument("--only", default="")
            p.add_argument("--out", required=True)
    a = ap.parse_args(argv)
    card = cardlib.load_card(a.card)
    errs = cardlib.validate(card)
    if errs:
        for e in errs:
            print("card error:", e, file=sys.stderr)
        return 2
    if a.cmd == "check":
        print(f"{card.card}: ok, {len(card.steps)} steps")
        return 0
    only = {x for x in getattr(a, "only", "").split(",") if x}   # plan and check have no --only
    unknown = only - {s.id for s in card.steps}
    if unknown:
        print("card error: --only names steps not on the card: " + ", ".join(sorted(unknown)), file=sys.stderr)
        return 2
    if a.cmd == "plan":
        print("\n".join(plan(card)))
        return 0
    phone = AdbPhone(a.adb, a.serial, a.logcat)
    ctl = Controls(a.stub, a.sink, a.bridge)
    out = Path(a.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w") as f:
        def emit(rec):
            f.write(json.dumps(rec) + "\n")
            f.flush()
            tail = rec["why"][0] if rec["why"] else ""
            print(f"  {rec['n']:>2} {rec['verdict']:<4} {rec['id']:<28} {tail}", flush=True)
        records = run_card(phone, card, ctl, only, emit)
        s = summary(records, card)
        f.write(json.dumps(s) + "\n")
    print(f"card {card.card}: {s['pass']} pass, {s['fail']} fail, {s['skip']} skip -> {out}")
    return 1 if s["fail"] else 0


if __name__ == "__main__":
    sys.exit(main())
