#!/usr/bin/env python3
"""
Scans an `adb logcat -v threadtime` capture for what tools/emu-smoke.sh must never let through.
Standard library only. Prints one finding per line and exits 1 when there is any.

  FATAL / ANR          a crash or "not responding" for the app
  recognizer at start  a speech-recognizer error before it ever became ready (the v47 error 5:
                       every wake died in "STT start failed before ready")
  wake listener        "Wake word error", or a wake start that never armed
  stuck                the speaking watchdog fired, or STT never became ready

Usage: emu_logcheck.py LOGCAT_FILE [--package app.wakelark]
"""
import argparse
import re
import sys

LINE = re.compile(r"^\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(\S+?)\s*:\s?(.*)$")
TRACE = re.compile(r"STT trace\[(\d+)\] (\w+)")
ERR = re.compile(r"STT trace\[(\d+)\] onError code=(\d+)")


def scan(lines: list[str], package: str) -> list[str]:
    found: list[str] = []
    ready: set[str] = set()
    started: set[str] = set()
    pid_of_app = set()
    for raw in lines:
        m = LINE.match(raw)
        if not m:
            continue
        pid, _tid, level, tag, msg = m.groups()
        if tag == "WakelarkApp" and msg.startswith("Application started"):
            pid_of_app.add(pid)
        if "FATAL EXCEPTION" in msg and level == "E":
            found.append(f"FATAL: {msg[:100]}")
        if tag == "AndroidRuntime" and level == "E" and package in msg:
            found.append(f"FATAL: {msg[:100]}")
        if re.search(rf"ANR in {re.escape(package)}", msg) or (tag == "ActivityManager" and "not responding" in msg and package in msg):
            found.append(f"ANR: {msg[:100]}")
        if tag == "WakelarkApp" and msg.startswith("UNCAUGHT"):
            found.append(f"FATAL: {msg[:100]}")
        if re.search(rf"Process {re.escape(package)} \(pid \d+\) has died", msg):
            found.append(f"process died: {msg[:100]}")
        t = TRACE.search(msg)
        if t and tag == "AndroidSttEngine":
            if t.group(2) == "startListening":
                started.add(t.group(1))
            elif t.group(2) == "onReadyForSpeech":
                ready.add(t.group(1))
        e = ERR.search(msg)
        if e and tag == "AndroidSttEngine" and e.group(1) not in ready:
            found.append(f"recognizer error {e.group(2)} at start (trace {e.group(1)} never became ready)")
        if tag == "VoiceService" and re.search(r"STT never became ready|STT start failed before ready|STT not ready after", msg):
            found.append(f"STT never ready: {msg[:90]}")
        if tag == "VoiceService" and "no speech, reply or job behind it" in msg:
            found.append("speaking watchdog fired")
        if "Wake word error" in msg or "Wake word start exception" in msg:
            found.append(f"wake listener: {msg[:90]}")
    seen, out = set(), []
    for f in found:
        if f not in seen:
            seen.add(f)
            out.append(f)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("logfile")
    ap.add_argument("--package", default="app.wakelark")
    args = ap.parse_args()
    with open(args.logfile, errors="replace") as fh:
        findings = scan(fh.read().splitlines(), args.package)
    for f in findings:
        print(f)
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
