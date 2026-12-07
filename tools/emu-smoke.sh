#!/usr/bin/env bash
# Emulator smoke test: boots an AVD headless, installs the app, drives it against a stub
# bridge and fails on what reached the phone in earlier versions (crashes, a recognizer that
# never becomes ready, a wake listener that never arms, a Settings page that will not open,
# a directive with no result line). About 4 minutes. Details: README.md, Testing.
#
#   tools/emu-smoke.sh                       build the emulator variant and run everything
#   tools/emu-smoke.sh --apk PATH            use an APK built with `./gradlew assembleEmulator`
#   tools/emu-smoke.sh --no-build            use app/build/outputs/apk/emulator/wakelark.apk as is
#   --avd NAME (EMU_AVD, else wakelark-test)  --port N (5570)  --keep (leave the emulator running)
#   --contract strict|warn|off   a directive with no `Directive` result line fails (default), warns, or is not checked
#   --budget SECONDS (480)       runtime that counts as a failure when exceeded
#   --out DIR                    keep logcat, stub log and summary there (default: a temp dir)
#   --card FILE                  after the smoke run, drive the steps of a test card (tools/cards/*.yaml) with tools/emu_card.py;
#                                the card's report is DIR/card-report.jsonl and any failed step fails the run
#   --card-only                  with --card: skip the Settings pages and the directive forms (that is tools/emu-card.sh)
#   --only ID,ID                 with --card: run just those steps
#   --bridge-url URL             with --card: answer with a real bridge already listening there (an owner bridge on a scratch
#                                directory) instead of the stub; steps that say bridge: real run only then
#   --hostmic                    give the emulator a virtual microphone (a PulseAudio null sink, never the speaker) so a
#                                step's wake clip is heard by the real wake model; needs pactl and paplay
#
# Exit: 0 pass, 1 a check failed, 2 the environment could not run (no SDK, AVD, KVM, or another emulator is up).
# The emulator image has no speech recognizer and no TTS engine, so the build carries two stand-ins
# (src/emulator/.../StubSpeech.kt) and a hook receiver (DebugHooks.kt); none of it is in the shipped debug APK or a release build.
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}
ADBBIN=$SDK/platform-tools/adb
EMUBIN=$SDK/emulator/emulator
PKG=app.wakelark
AVD=${EMU_AVD:-wakelark-test}; PORT=5570; KEEP=0; BUILD=1; APK=""; CONTRACT=strict; BUDGET=480; OUT=""
CARD=""; CARDONLY=0; ONLY=""; BRIDGE_URL=""; HOSTMIC=0; SINK=wl_emu_mic
PY=${PYTHON:-python3}

while [ $# -gt 0 ]; do case "$1" in
  --apk) APK=$2; BUILD=0; shift;; --no-build) BUILD=0;; --avd) AVD=$2; shift;; --port) PORT=$2; shift;;
  --keep) KEEP=1;; --card) CARD=$2; shift;; --card-only) CARDONLY=1;; --only) ONLY=$2; shift;; --bridge-url) BRIDGE_URL=$2; shift;; --hostmic) HOSTMIC=1;; --contract) CONTRACT=$2; shift;; --budget) BUDGET=$2; shift;; --out) OUT=$2; shift;;
  -h|--help) sed -n 2,31p "$0"; exit 0;; *) echo "emu-smoke: unknown argument $1" >&2; exit 2;; esac; shift; done

T0=$(date +%s)
now() { echo $(( $(date +%s) - T0 )); }
say() { printf '[%3ss] %s\n' "$(now)" "$*"; }
FAILS=()
fail() { FAILS+=("$*"); say "FAIL: $*"; }
env_error() { echo "emu-smoke: $*" >&2; exit 2; }

[ -x "$ADBBIN" ] && [ -x "$EMUBIN" ] || env_error "Android SDK not found at $SDK (set ANDROID_SDK_ROOT)"
"$EMUBIN" -list-avds | grep -qx "$AVD" || env_error "no AVD named $AVD"
[ -r /dev/kvm ] && [ -w /dev/kvm ] || env_error "no access to /dev/kvm (the emulator would be unusably slow)"
OTHERS=$("$ADBBIN" devices | awk '/^emulator-/ {print $1}' | grep -vx "emulator-$PORT" || true)
[ -z "$OTHERS" ] || env_error "another emulator is running ($OTHERS); only one at a time"
. "$ROOT/tools/device-lock.sh"; device_lock emulator "avd $AVD"   # a second run refuses here (exit 2) instead of sharing the emulator
if [ -z "$OUT" ]; then OUT=$(mktemp -d /tmp/emu-smoke.XXXXXX); fi
mkdir -p "$OUT"
SERIAL=emulator-$PORT
adb() { "$ADBBIN" -s "$SERIAL" "$@"; }
LOGCAT=$OUT/logcat.txt; STUBLOG=$OUT/stub.log; EMULOG=$OUT/emulator.log
EMU_PID=""; STUB_PID=""; LOGCAT_PID=""

cleanup() {
  [ -n "$LOGCAT_PID" ] && kill "$LOGCAT_PID" 2>/dev/null
  [ -n "$STUB_PID" ] && kill "$STUB_PID" 2>/dev/null
  [ -n "${SINK_MOD:-}" ] && pactl unload-module "$SINK_MOD" 2>/dev/null
  if [ "$KEEP" = 0 ] && [ -n "$EMU_PID" ]; then
    adb emu kill >/dev/null 2>&1
    for _ in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$EMU_PID" 2>/dev/null || break; sleep 1; done
    kill "$EMU_PID" 2>/dev/null; sleep 1; kill -9 "$EMU_PID" 2>/dev/null
    pkill -f "qemu-system-x86_64.*-avd $AVD" 2>/dev/null || true
  fi
}
trap cleanup EXIT

# ---- 1. the APK -------------------------------------------------------------------------
if [ "$BUILD" = 1 ]; then
  say "building the emulator variant"
  ( cd "$ROOT" && ./gradlew -q assembleEmulator ) > "$OUT/build.log" 2>&1 \
    || { tail -20 "$OUT/build.log"; env_error "assembleEmulator failed"; }
fi
[ -n "$APK" ] || APK=$ROOT/app/build/outputs/apk/emulator/wakelark.apk
[ -s "$APK" ] || env_error "no APK at $APK (run ./gradlew assembleEmulator)"

# ---- 2. the stub bridge -----------------------------------------------------------------
if [ -n "$BRIDGE_URL" ]; then
  BPORT=$(echo "$BRIDGE_URL" | sed -E 's#^.*:([0-9]+)/?$#\1#')
  curl -fs "http://127.0.0.1:$BPORT/health" >/dev/null 2>&1 || env_error "no bridge answering at $BRIDGE_URL"
  FORMS=(); say "real bridge on :$BPORT (the directive forms are not run against it)"
else
BPORT=$("$PY" -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1])')
"$PY" "$ROOT/tools/stub_bridge.py" --port "$BPORT" > "$STUBLOG" 2>&1 &
STUB_PID=$!
for _ in $(seq 20); do curl -fs "http://127.0.0.1:$BPORT/health" >/dev/null 2>&1 && break; sleep 0.3; done
curl -fs "http://127.0.0.1:$BPORT/health" >/dev/null 2>&1 || { cat "$STUBLOG"; env_error "stub bridge did not start"; }
mapfile -t FORMS < <(curl -fs "http://127.0.0.1:$BPORT/_stub/forms" | "$PY" -c 'import json,sys;print("\n".join(json.load(sys.stdin)))')
[ "${#FORMS[@]}" -gt 0 ] || env_error "the stub bridge returned no directive forms"
say "stub bridge on :$BPORT with ${#FORMS[@]} directive forms"
fi

# ---- 3. boot the emulator ---------------------------------------------------------------
"$ADBBIN" start-server >/dev/null 2>&1
AUDIOFLAG=-no-audio; SINK_MOD=""
if [ "$HOSTMIC" = 1 ]; then
  command -v pactl >/dev/null && command -v paplay >/dev/null || env_error "--hostmic needs pactl and paplay"
  # A null sink: what is played into it is heard by the emulator's microphone and goes nowhere else. The emulator's own output goes there too.
  SINK_MOD=$(pactl load-module module-null-sink sink_name="$SINK" sink_properties=device.description=wakelark-emu-mic) || env_error "could not create the virtual microphone"
  AUDIOFLAG=-allow-host-audio
fi
PULSE_SERVER=${PULSE_SERVER:-unix:${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/pulse/native} PULSE_SOURCE=$SINK.monitor PULSE_SINK=$SINK nohup "$EMUBIN" -avd "$AVD" -port "$PORT" -no-window $AUDIOFLAG -no-snapshot -no-boot-anim -no-metrics \
  -read-only -gpu swiftshader_indirect -memory 3072 > "$EMULOG" 2>&1 &
EMU_PID=$!
for i in $(seq 120); do
  kill -0 "$EMU_PID" 2>/dev/null || { tail -5 "$EMULOG"; env_error "the emulator exited while booting"; }
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  sleep 2
done
[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] || env_error "the emulator did not finish booting in 240 s"
say "emulator booted"
[ "$HOSTMIC" = 1 ] && adb emu avd hostmicon >/dev/null 2>&1

# ---- 4. install, permissions, stand-in speech services ----------------------------------
adb install -r -g "$APK" > "$OUT/install.log" 2>&1 || { cat "$OUT/install.log"; fail "install failed"; exit 1; }
for p in RECORD_AUDIO CAMERA READ_CONTACTS CALL_PHONE ANSWER_PHONE_CALLS SEND_SMS POST_NOTIFICATIONS ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do
  adb shell pm grant "$PKG" "android.permission.$p" >/dev/null 2>&1
done
adb shell settings put secure voice_recognition_service "$PKG/$PKG.debug.StubRecognitionService"
adb shell settings put secure tts_default_synth "$PKG"
adb reverse "tcp:$BPORT" "tcp:$BPORT" >/dev/null
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard >/dev/null 2>&1
adb logcat -c
adb logcat -v threadtime > "$LOGCAT" 2>&1 &
LOGCAT_PID=$!

hook() { adb shell "am broadcast -n $PKG/.debug.DebugHooks -a app.wakelark.debug.HOOK $*" >/dev/null 2>&1; }
# waitlog PATTERN SECONDS [FROM_LINE]: first matching logcat line number after FROM_LINE, or nothing
waitlog() {
  local pat=$1 secs=$2 from=${3:-1} n i
  for i in $(seq $((secs * 4))); do
    n=$(tail -n +"$from" "$LOGCAT" | grep -nE "$pat" | head -1 | cut -d: -f1)
    [ -n "$n" ] && { echo $((from + n - 1)); return 0; }
    sleep 0.25
  done
  return 1
}
nlines() { wc -l < "$LOGCAT"; }

# ---- 5. start the app against the stub --------------------------------------------------
hook --es cmd config --es url "http://127.0.0.1:$BPORT"
waitlog 'DebugHook: config ok' 15 >/dev/null || { fail "the test hook did not answer (is this the emulator variant?)"; exit 1; }
adb shell am start -n "$PKG/.ui.MainActivity" >/dev/null 2>&1
say "app started"

waitlog 'AndroidSttEngine: Android STT Ready' 60 >/dev/null && say "STT ready" || fail "STT never became ready within 60 s"
waitlog 'KwsWakeWord: Wake phrase listener armed' 60 >/dev/null && say "wake listener armed" || fail "wake listener not armed within 60 s"
for _ in $(seq 40); do curl -fs "http://127.0.0.1:$BPORT/_stub/requests" | grep -q '"/v1/state"' && break; sleep 0.5; done
curl -fs "http://127.0.0.1:$BPORT/_stub/requests" | grep -q '"/v1/state"' && say "phone-state POST seen" || fail "no phone-state POST reached the bridge"

# ---- 6. Settings pages ------------------------------------------------------------------
if [ "$CARDONLY" = 0 ]; then
L=$(nlines)
hook --es cmd open --es name settings
waitlog 'DebugHook: open (ok|failed)' 10 "$L" >/dev/null
sleep 2
hook --es cmd page --es name ALL
if waitlog 'DebugHook: page (ok|failed)' 20 "$L" >/dev/null; then
  waitlog 'DebugHook: page ok [0-9]+ pages|DebugHook: page failed' 15 "$L" >/dev/null || true
  PAGES_OK=$(tail -n +"$L" "$LOGCAT" | grep -cE 'DebugHook: page [A-Z_]+ ok$' || true)
  PAGES_BAD=$(tail -n +"$L" "$LOGCAT" | grep -E 'DebugHook: page (failed|[A-Z_]+ failed)' | sed 's/.*DebugHook: //' | paste -sd, - || true)
  [ -z "$PAGES_BAD" ] || fail "Settings page(s) failed to open: $PAGES_BAD"
  [ "$PAGES_OK" -ge 8 ] || fail "only $PAGES_OK Settings pages opened (expected at least 8)"
  say "Settings pages opened: $PAGES_OK"
else
  fail "Settings page hook gave no answer (Settings screen not on top?)"
fi
tail -n +"$L" "$LOGCAT" | grep -qE 'Settings error|Crash during init' && fail "the Settings screen reported an error while opening"
L=$(nlines)
hook --es cmd open --es name phonecommands; sleep 2
adb shell dumpsys activity activities 2>/dev/null | grep -m1 'topResumedActivity' | grep -q PhoneCommandsActivity \
  && say "Phone commands screen opened" || fail "Phone commands screen did not open"
adb shell am start -n "$PKG/.ui.MainActivity" >/dev/null 2>&1; sleep 1
fi

# ---- 7. a wake, an utterance, a reply carrying each directive form ----------------------
# status: turnInFlight=false and the recognizer is idle enough to take the next utterance
settle() {
  local i from
  from=$(nlines)
  for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
    hook --es cmd status
    waitlog 'DebugHook: status ok' 3 "$from" >/dev/null && tail -n +"$from" "$LOGCAT" | grep 'DebugHook: status ok' | tail -1 | grep -q 'turnInFlight=false' && return 0
    from=$(nlines); sleep 0.5
  done
  return 1
}
ask() { # ask "words": say it into the open listen, waking first when none is open
  local from i
  for i in 1 2 3 4 5 6; do
    from=$(nlines)
    hook --es cmd say --es text "'$1'"
    waitlog 'DebugHook: say (ok|failed)' 4 "$from" >/dev/null
    tail -n +"$from" "$LOGCAT" | grep -q 'DebugHook: say ok' && return 0
    hook --es cmd wake; sleep 1.2
  done
  return 1
}

RESULT_RE='Directive: *result kind=([A-Za-z0-9_.-]+) ok=(true|false) said="'
BAD_KIND_RE='^(fallback|unhandled|unknown|none|dropped)$'
WAIT=10; MISSES=0
OKN=0; NOCONTRACT=0; FALLBACKS=0; NOTRUN=0
echo "---- directive forms ----"
[ "$CARDONLY" = 1 ] && FORMS=()
for i in "${!FORMS[@]}"; do
  if [ "$(now)" -gt $((BUDGET - 25)) ]; then NOTRUN=$((${#FORMS[@]} - i)); fail "over budget: forms $i..$((${#FORMS[@]} - 1)) were not run"; break; fi
  L=$(nlines)
  if ! ask "stubtest $i"; then fail "could not inject the utterance for form $i [[do: ${FORMS[$i]}]]"; continue; fi
  # refresh phone state and open setting are taken before the generic directive line, so their result line counts as arrival
  if waitlog "Phone directive from the assistant|$RESULT_RE" 20 "$L" >/dev/null; then
    # the emulator's first CameraX start retries for up to ~20 s; camera forms get longer, and their failure line still counts
    W=$WAIT; echo "${FORMS[$i]}" | grep -qiE 'look at this|camera|photo' && W=30
    waitlog "$RESULT_RE" "$W" "$L" >/dev/null
    line=$(tail -n +"$L" "$LOGCAT" | grep -E "$RESULT_RE" | head -1)
    n=$(tail -n +"$L" "$LOGCAT" | grep -cE "$RESULT_RE" || true)
    if [ -z "$line" ]; then
      NOCONTRACT=$((NOCONTRACT + 1)); MISSES=$((MISSES + 1)); [ "$MISSES" -ge 3 ] && WAIT=3  # a build with no contract line at all: do not spend 10 s on each form
      printf '  %-2s no result line   [[do: %s]]\n' "$i" "${FORMS[$i]}"
      [ "$CONTRACT" = strict ] && fail "directive '${FORMS[$i]}': no Directive result line within ${W} s"
    else
      kind=$(echo "$line" | sed -E "s/.*result kind=([A-Za-z0-9_.-]+) .*/\1/")
      printf '  %-2s %-16s [[do: %s]]\n' "$i" "$kind" "${FORMS[$i]}"
      if echo "$kind" | grep -qE "$BAD_KIND_RE"; then FALLBACKS=$((FALLBACKS + 1)); [ "$CONTRACT" != off ] && fail "directive '${FORMS[$i]}' went to the fallback (kind=$kind)"; fi
      [ "$n" -le 1 ] || fail "directive '${FORMS[$i]}': $n result lines (exactly one expected)"
      OKN=$((OKN + 1)); MISSES=0
    fi
  else
    fail "form $i never reached the phone as a directive: [[do: ${FORMS[$i]}]]"
  fi
  settle || say "note: phone still busy after form $i"
done
[ "$CONTRACT" = warn ] && [ "$NOCONTRACT" -gt 0 ] && say "WARN: $NOCONTRACT directives without a result line (contract mode: warn)"

# ---- 7c. a held reply: pause, stays paused, resume, go back (VoiceService split step 13a, dev 2026-12-02) ----
# Barge-in, talk-over and the conversation endings touch this code too. The emulator speaker has talk-over off, so the hold
# comes from the wake-word barge-in during the reply.
if [ "$CARDONLY" = 0 ] && [ -z "$BRIDGE_URL" ]; then
  echo "---- held reply ----"
  LONG="Here are the planets. Mercury is the first. Venus is the second. Earth is the third. Mars is the fourth. Jupiter is the fifth. Saturn is the sixth. Uranus is the seventh. Neptune is the eighth. That is all of them."
  curl -fs -X POST -H 'Content-Type: application/json' -d "{\"rules\":[{\"match\":\"stubtest long\",\"reply\":\"$LONG\"},{\"match\":\"stubtest slow\",\"reply\":\"The slow answer arrived.\",\"delay\":8}]}" \
    "http://127.0.0.1:$BPORT/_stub/script" >/dev/null || fail "held reply: the stub did not take the long-reply rule"
  settle || say "note: phone still busy before the held-reply check"
  # step NAME WORDS PATTERN: wake, say WORDS, and expect PATTERN in the log within 10 s
  step() {
    local from; from=$(nlines)
    hook --es cmd wake; sleep 1.2
    ask "$2" && waitlog "$3" 10 "$from" >/dev/null && { say "held reply: $1"; return 0; }
    fail "held reply: $1 (no /$3/ after saying \"$2\")"; tail -n +"$from" "$LOGCAT" | grep -E 'VoiceService' | tail -5 | sed 's/^/      /'; return 1
  }
  L=$(nlines)
  if ask "stubtest long" && waitlog 'Barge-in armed' 20 "$L" >/dev/null; then
    hook --es cmd wake
    if waitlog 'Reply held: [0-9]+ sentences' 8 "$L" >/dev/null; then
      say "held reply: a wake during the reply held it"
      L2=$(nlines)
      if ask "pause" && waitlog 'Reply paused: [0-9]+ sentences kept' 10 "$L2" >/dev/null; then
        say "held reply: paused"
        L3=$(nlines); sleep 10
        if tail -n +"$L3" "$LOGCAT" | grep -q 'Resuming the reply'; then fail "held reply: a paused reply resumed by itself"; else say "held reply: stayed paused for 10 s"; fi
        step "resumed" "resume" 'Resuming the reply: [0-9]+ sentences' && step "seek back" "go back" 'Reply seek [A-Za-z]+(\([^)]*\))?: sentence [0-9]+'
      else
        fail "held reply: \"pause\" gave no 'Reply paused' line"; tail -n +"$L2" "$LOGCAT" | grep -E 'VoiceService' | tail -5 | sed 's/^/      /'
      fi
    else
      fail "held reply: a wake during the long reply did not hold it"; tail -n +"$L" "$LOGCAT" | grep -E 'VoiceService|Barge' | tail -6 | sed 's/^/      /'
    fi
  else
    fail "held reply: the long reply never armed barge-in"
  fi
  # A wake while the assistant is thinking drops the request (split step 13b): the stub holds "stubtest slow" for 8 s.
  settle || say "note: phone still busy before the thinking check"
  L=$(nlines)
  if ask "stubtest slow" && waitlog 'Sending query to the assistant' 10 "$L" >/dev/null; then
    sleep 2; T=$(nlines); hook --es cmd wake
    if waitlog 'Barge-in: wake phrase while the assistant is thinking' 6 "$T" >/dev/null; then
      say "wake while thinking: request dropped"
      sleep 9
      if tail -n +"$T" "$LOGCAT" | grep -qE 'Turn: first reply text|slow answer arrived'; then fail "wake while thinking: the dropped reply was still spoken"; else say "wake while thinking: the old reply never started"; fi
    else
      fail "wake while thinking: no 'while the assistant is thinking' line"; tail -n +"$T" "$LOGCAT" | grep -E 'VoiceService|Barge' | tail -6 | sed 's/^/      /'
    fi
  else
    fail "wake while thinking: the slow request never went out"
  fi
  curl -fs -X POST -H 'Content-Type: application/json' -d '{"rules":[]}' "http://127.0.0.1:$BPORT/_stub/script" >/dev/null
  settle || say "note: phone still busy after the held-reply check"
fi

# ---- 7d. follow-up and ending (VoiceService split step 14, dev 2026-12-02): Keep listening off, the default ----------------
# A reply that asks nothing opens no window; a reply ending in "?" opens one that takes a turn with no wake, or ends in silence.
if [ "$CARDONLY" = 0 ] && [ -z "$BRIDGE_URL" ]; then
  echo "---- follow-up and ending ----"
  curl -fs -X POST -H 'Content-Type: application/json' \
    -d '{"rules":[{"match":"stubtest plain","reply":"That is done."},{"match":"stubtest ask","reply":"Do you want the next one?"},{"match":"stubtest answer","reply":"Okay, noted."}]}' \
    "http://127.0.0.1:$BPORT/_stub/script" >/dev/null || fail "follow-up: the stub did not take its rules"
  dump() { tail -n +"$1" "$LOGCAT" | grep -E 'VoiceService' | tail -5 | sed 's/^/      /'; }
  # 7d-1: no question, no window
  settle || say "note: phone still busy before the follow-up checks"
  L=$(nlines)
  if ask "stubtest plain" && waitlog 'Keep listening off: the reply asked nothing' 15 "$L" >/dev/null; then
    sleep 6
    if tail -n +"$L" "$LOGCAT" | grep -q 'Follow-up: reopening mic'; then fail "follow-up: a reply that asked nothing reopened the mic"; dump "$L"; else say "follow-up: a plain reply ended the conversation"; fi
  else
    fail "follow-up: no 'the reply asked nothing' line after a plain reply"; dump "$L"
  fi
  # 7d-2: a question opens the window and a turn with no wake is taken
  settle; L=$(nlines)
  if ask "stubtest ask" && waitlog 'Follow-up: reopening mic for [0-9]+ms' 15 "$L" >/dev/null; then
    sleep 1; T=$(nlines)
    hook --es cmd say --es text "'stubtest answer'"   # no wake: the open window must take it
    if waitlog 'DebugHook: say ok' 4 "$T" >/dev/null && waitlog 'Sending query to the assistant.*stubtest answer' 10 "$T" >/dev/null; then
      say "follow-up: the window took a turn with no wake"
    else
      fail "follow-up: the open window did not take a turn with no wake"; dump "$T"
    fi
  else
    fail "follow-up: a reply ending in a question did not reopen the mic"; dump "$L"
  fi
  # 7d-3: the window ends in silence, once
  settle; L=$(nlines)
  if ask "stubtest ask" && waitlog 'Follow-up: reopening mic for [0-9]+ms' 15 "$L" >/dev/null; then
    E=$(waitlog 'Follow-up window [0-9]+ms elapsed with no speech' 25 "$L")
    if [ -n "$E" ]; then
      sleep 4
      if tail -n +"$E" "$LOGCAT" | grep -q 'Follow-up: reopening mic'; then fail "follow-up: the mic reopened after the window ended"; dump "$E"; else say "follow-up: the window ended in silence and stayed closed"; fi
    else
      fail "follow-up: the window never ended in silence"; dump "$L"
    fi
  else
    fail "follow-up: the second question did not reopen the mic"; dump "$L"
  fi
  curl -fs -X POST -H 'Content-Type: application/json' -d '{"rules":[]}' "http://127.0.0.1:$BPORT/_stub/script" >/dev/null
  settle || say "note: phone still busy after the follow-up checks"
fi

# ---- 7f. a call during a reply holds it, and the carry-on question resumes it whole (split step 14c) --------------------
# The emulator's modem fakes a call (adb emu gsm); proven to set the call audio mode on the 14c run (dev 2026-12-02).
if [ "$CARDONLY" = 0 ] && [ -z "$BRIDGE_URL" ]; then
  echo "---- call hold ----"
  LONG="Here are the planets. Mercury is the first. Venus is the second. Earth is the third. Mars is the fourth. Jupiter is the fifth. Saturn is the sixth. Uranus is the seventh. Neptune is the eighth. That is all of them."
  curl -fs -X POST -H 'Content-Type: application/json' -d "{\"rules\":[{\"match\":\"stubtest long\",\"reply\":\"$LONG\"}]}" "http://127.0.0.1:$BPORT/_stub/script" >/dev/null
  tailvs() { tail -n +"$1" "$LOGCAT" | grep -E 'VoiceService|CallState|Telecom' | tail -5 | sed 's/^/      /'; }
  settle; L=$(nlines)
  if ask "stubtest long" && waitlog 'Utterance started|Barge-in armed' 20 "$L" >/dev/null; then
    sleep 1; adb emu gsm call 5551234 >/dev/null 2>&1; sleep 2; adb emu gsm accept 5551234 >/dev/null 2>&1
    if waitlog 'A call has the audio' 10 "$L" >/dev/null && waitlog 'Reply held for the call: [0-9]+ sentences' 6 "$L" >/dev/null; then
      HELD=$(tail -n +"$L" "$LOGCAT" | grep -oE 'Reply held for the call: [0-9]+' | tail -1 | grep -oE '[0-9]+$')
      say "call hold: a call held the reply ($HELD sentences)"
      C=$(nlines); sleep 3; adb emu gsm cancel 5551234 >/dev/null 2>&1
      if waitlog 'Call ended .* asking whether to carry on' 20 "$C" >/dev/null; then
        say "call hold: the call end asked to carry on"
        Y=$(nlines); sleep 3; hook --es cmd say --es text "'yes'"
        if waitlog 'Resuming the (held )?reply' 10 "$Y" >/dev/null; then
          GOT=$(tail -n +"$Y" "$LOGCAT" | grep -oE 'Resuming the (held )?reply: [0-9]+' | head -1 | grep -oE '[0-9]+$')
          [ "$GOT" = "$HELD" ] && say "call hold: yes resumed all $GOT held sentences" || fail "call hold: held $HELD sentences but resumed ${GOT:-?}"
        else
          fail "call hold: yes did not resume the reply"; tailvs "$Y"
        fi
      else
        fail "call hold: no carry-on question after the call ended"; tailvs "$C"
      fi
    else
      fail "call hold: the call did not take the audio and hold the reply"; tailvs "$L"
      adb emu gsm cancel 5551234 >/dev/null 2>&1
    fi
  else
    fail "call hold: the long reply did not start"
  fi
  curl -fs -X POST -H 'Content-Type: application/json' -d '{"rules":[]}' "http://127.0.0.1:$BPORT/_stub/script" >/dev/null
  settle || say "note: phone still busy after the call check"
fi

# ---- 7g. an incoming call on an idle phone reaches announceCall (split step 15, dev 2026-12-02) ----------------------------
# The ringing notification goes MessageListener -> Hub.onRinging -> announceCall. With no Bluetooth mic held the emulator can only
# show the refusal line; the spoken name-only line needs earbuds (in person). onCallGone logs nothing, so nothing is checked after.
if [ "$CARDONLY" = 0 ] && [ -z "$BRIDGE_URL" ]; then
  echo "---- incoming call announce ----"
  adb shell cmd notification allow_listener "$PKG/$PKG.texts.MessageListener" >/dev/null 2>&1
  settle || say "note: phone still busy before the incoming-call check"
  L=$(nlines); adb emu gsm call 5557654 >/dev/null 2>&1
  if ! waitlog 'MessageListener.*incoming call \(' 8 "$L" >/dev/null; then
    fail "incoming call: the listener never saw the ringing call (listener access, or the dialer's notification is not CATEGORY_CALL/ringing)"
    tail -n +"$L" "$LOGCAT" | grep -E 'MessageListener|Telecom|Dialer' | tail -5 | sed 's/^/      /'
  else
    waitlog 'Incoming call not announced|Announcing an incoming call' 8 "$L" >/dev/null
    A=$(tail -n +"$L" "$LOGCAT" | grep -oE 'Incoming call not announced: [^"]*|Announcing an incoming call[^"]*' | head -1)
    case "$A" in
      *"a turn is in progress"*) fail "incoming call: phone not idle at ring (a turn was in progress)";;
      *"no earbuds connected"*|Announcing*) say "incoming call: reached announceCall ($A)";;
      "") fail "incoming call: the listener saw the call but announceCall stood down with no line"
          tail -n +"$L" "$LOGCAT" | grep -E 'VoiceService|MessageListener|Hub' | tail -5 | sed 's/^/      /';;
      *) fail "incoming call: announceCall refused for another reason ($A)";;
    esac
  fi
  adb emu gsm cancel 5557654 >/dev/null 2>&1; sleep 2
fi

# ---- 7b. a test card, driven by tools/emu_card.py --------------------------------------------
if [ -n "$CARD" ]; then
  echo "---- test card $CARD ----"
  CARDARGS=(--adb "$ADBBIN" --serial "$SERIAL" --logcat "$LOGCAT" --stub "http://127.0.0.1:$BPORT" --out "$OUT/card-report.jsonl")
  [ -n "$ONLY" ] && CARDARGS+=(--only "$ONLY")
  [ -n "$BRIDGE_URL" ] && CARDARGS+=(--bridge real)
  [ "$HOSTMIC" = 1 ] && CARDARGS+=(--sink "$SINK")
  "$PY" "$ROOT/tools/emu_card.py" run --card "$CARD" "${CARDARGS[@]}"
  CRC=$?
  [ "$CRC" = 0 ] || fail "test card $(basename "$CARD"): see $OUT/card-report.jsonl (exit $CRC)"
fi

# ---- 8. whole-run log checks ------------------------------------------------------------
sleep 1
"$PY" "$ROOT/tools/emu_logcheck.py" "$LOGCAT" --package "$PKG" > "$OUT/findings.txt"
if [ -s "$OUT/findings.txt" ]; then while IFS= read -r f; do fail "$f"; done < "$OUT/findings.txt"; fi

# ---- 9. result --------------------------------------------------------------------------
ELAPSED=$(now)
[ "$ELAPSED" -le "$BUDGET" ] || fail "runtime ${ELAPSED}s is over the ${BUDGET}s budget"
echo "---- result ----"
echo "directives with a result line: $OKN/${#FORMS[@]}  (contract=$CONTRACT)"
echo "logs: $OUT"
if [ ${#FAILS[@]} -eq 0 ]; then echo "EMU SMOKE PASS in ${ELAPSED}s"; exit 0; fi
printf 'EMU SMOKE FAIL in %ss: %d problem(s)\n' "$ELAPSED" "${#FAILS[@]}"
printf '  - %s\n' "${FAILS[@]}"
exit 1
