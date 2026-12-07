#!/usr/bin/env bash
# Runs a test card on the emulator: `tools/emu-smoke.sh --card FILE --card-only`, so the build, the emulator boot,
# the stand-in speech services and the stub bridge are the smoke test's own. One emulator at a time on this box.
#
#   tools/emu-card.sh tools/cards/emulator.yaml [--only id,id] [--hostmic] [--bridge-url URL] [--no-build] [--apk PATH] [--out DIR] [--avd NAME]
#
# The report is DIR/card-report.jsonl, one line per step and a summary line; the exit code is 0 only when no step failed.
# `tools/emu_card.py plan --card FILE` shows which steps the emulator runs and which it skips, without booting anything.
# AVD: EMU_AVD, else wakelark-test, else isaac-test (the default android-34 image), else test_device.
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n 2,9p "$0"; exit 2; }
CARD=$1; shift
[ -f "$CARD" ] || { echo "emu-card: no card at $CARD" >&2; exit 2; }
PY=${PYTHON:-python3}
"$PY" "$HERE/cardlib.py" "$CARD" || exit 2
if [ -z "${EMU_AVD:-}" ]; then
  SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}
  for a in wakelark-test isaac-test test_device; do "$SDK/emulator/emulator" -list-avds | grep -qx "$a" && { export EMU_AVD=$a; break; }; done
fi
exec "$HERE/emu-smoke.sh" --card "$CARD" --card-only "$@"
