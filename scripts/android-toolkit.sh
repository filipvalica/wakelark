#!/bin/bash
# android-toolkit.sh -- small build/test helpers for Wakelark.
# Usage: scripts/android-toolkit.sh {preflight|clean|build|test|monkey|install|logs|emulator} [args]
#
# Everything is configurable through environment variables; the defaults assume you run it
# from a clone of this repository with the Android SDK and a JDK 17 already installed.
#   ANDROID_HOME / ANDROID_SDK_ROOT  Android SDK (default: ~/Android/Sdk)
#   JAVA_HOME                        JDK 17 (default: whatever is on PATH)
#   ANDROID_SERIAL                   which device adb talks to (default: the only one attached)
#   PACKAGE_NAME                     app id (default: app.wakelark)
#   PROJECT_DIR                      repository root (default: this script's parent folder)
#   LOG_DIR                          where logs are written (default: $PROJECT_DIR/build/toolkit-logs)

set -uo pipefail

PROJECT_DIR="${PROJECT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
PACKAGE_NAME="${PACKAGE_NAME:-app.wakelark}"
TARGET_SERIAL="${ANDROID_SERIAL:-}"
LOG_DIR="${LOG_DIR:-$PROJECT_DIR/build/toolkit-logs}"
APK_PATH="$PROJECT_DIR/app/build/outputs/apk/debug/wakelark.apk"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
[ -n "${JAVA_HOME:-}" ] && export PATH="$JAVA_HOME/bin:$PATH"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
TIMESTAMP=$(date +%Y%m%d_%H%M%S)
mkdir -p "$LOG_DIR"

log_i() { echo "[$(date '+%T')] [INFO]  $1"; }
log_w() { echo "[$(date '+%T')] [WARN]  $1"; }
log_e() { echo "[$(date '+%T')] [ERROR] $1" >&2; }
die()   { log_e "$1"; exit 1; }

adb_cmd() {
    if [ -n "$TARGET_SERIAL" ]; then adb -s "$TARGET_SERIAL" "$@"; else adb "$@"; fi
}

wait_boot() {
    log_i "Waiting for the emulator to boot..."
    for _ in $(seq 1 60); do
        if adb_cmd shell getprop sys.boot_completed 2>/dev/null | grep -q "1"; then
            sleep 5
            log_i "Boot complete."
            return 0
        fi
        sleep 5
    done
    die "Emulator boot timeout"
}

do_preflight() {
    log_i "Preflight checks"
    local errors=0
    [ -d "$ANDROID_HOME" ] || { log_e "ANDROID_HOME not found: $ANDROID_HOME"; errors=$((errors + 1)); }
    command -v java >/dev/null 2>&1 || { log_e "java not on PATH (set JAVA_HOME to a JDK 17)"; errors=$((errors + 1)); }
    command -v adb >/dev/null 2>&1 || { log_e "adb not on PATH"; errors=$((errors + 1)); }
    local manifest="$PROJECT_DIR/app/src/main/AndroidManifest.xml"
    if [ -f "$manifest" ]; then
        grep -q "RECORD_AUDIO" "$manifest" || { log_e "Manifest lacks RECORD_AUDIO"; errors=$((errors + 1)); }
        grep -q "FOREGROUND_SERVICE_MICROPHONE" "$manifest" || { log_e "Manifest lacks FOREGROUND_SERVICE_MICROPHONE"; errors=$((errors + 1)); }
    else
        log_w "Manifest not found at $manifest, skipping source checks"
    fi
    [ "$errors" -eq 0 ] && log_i "Preflight: passed" || die "Preflight: $errors problem(s)"
}

do_emulator() {
    local action="${1:-start}" avd="${2:-test_device}"
    case "$action" in
        start)
            log_i "Starting emulator $avd"
            emulator -avd "$avd" -no-window -no-audio -accel on -gpu swiftshader_indirect > "$LOG_DIR/emulator.log" 2>&1 &
            wait_boot
            ;;
        stop)
            log_i "Stopping emulator"
            adb_cmd emu kill
            ;;
        *) die "Usage: emulator {start|stop} [avd_name]" ;;
    esac
}

do_clean() { (cd "$PROJECT_DIR" && ./gradlew clean); }

do_build() {
    local task="${1:-assembleDebug}"
    log_i "Building ($task)"
    cd "$PROJECT_DIR" || die "no such folder: $PROJECT_DIR"
    [ -x ./gradlew ] || die "gradlew not found in $PROJECT_DIR"
    ./gradlew "$task" --stacktrace | tee "$LOG_DIR/build-$TIMESTAMP.log"
    [ "${PIPESTATUS[0]}" -eq 0 ] || die "Build failed (log: $LOG_DIR/build-$TIMESTAMP.log)"
}

do_install() {
    [ -f "$APK_PATH" ] || die "APK not found at $APK_PATH (run: $0 build)"
    adb_cmd install -r "$APK_PATH"
    adb_cmd shell pm grant "$PACKAGE_NAME" android.permission.RECORD_AUDIO
    adb_cmd shell pm grant "$PACKAGE_NAME" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
}

do_monkey() {
    local pkg="${1:-$PACKAGE_NAME}" events="${2:-500}"
    log_i "Monkey test on $pkg ($events events)"
    adb_cmd logcat -c
    adb_cmd shell monkey -p "$pkg" --throttle 100 -v "$events" | tee "$LOG_DIR/monkey-$TIMESTAMP.log"
    local crashes
    crashes=$(adb_cmd logcat -d | grep -Ei "FATAL EXCEPTION|ANR in" | grep -c "$pkg")
    if [ "$crashes" -gt 0 ]; then
        log_e "Crashes or ANRs detected: $crashes"
        adb_cmd logcat -d | grep -Ei -A 20 "FATAL EXCEPTION|ANR in" > "$LOG_DIR/crashes-$TIMESTAMP.log"
        return 1
    fi
    log_i "No crashes."
}

do_logs() {
    if [ "${1:-}" == "--stream" ]; then
        shift
        log_i "Streaming app logs (Ctrl+C to stop)"
        adb_cmd logcat -v threadtime "AssistantApiClient:V" "MainActivity:V" "VoiceService:V" "AndroidSttEngine:V" "AndroidTtsEngine:V" "KwsWakeWordEngine:V" "AndroidRuntime:E" "$@"
    else
        local out="${1:-$LOG_DIR/app-logs_$TIMESTAMP.txt}"
        {
            echo "=== Wakelark log dump ==="
            echo "Device: $(adb_cmd shell getprop ro.product.model 2>/dev/null || echo unknown)"
            echo "App version: $(adb_cmd shell dumpsys package "$PACKAGE_NAME" 2>/dev/null | grep versionName | head -1)"
            echo "Timestamp: $(date)"
            echo
            adb_cmd logcat -d -s AssistantApiClient MainActivity VoiceService AndroidSttEngine AndroidTtsEngine KwsWakeWordEngine -t 2000
        } > "$out"
        log_i "Logs written to $out"
    fi
}

COMMAND="${1:-help}"
shift || true

case "$COMMAND" in
    preflight) do_preflight ;;
    emulator)  do_emulator "$@" ;;
    clean)     do_clean ;;
    build)     do_build "$@" ;;
    install)   do_install ;;
    test|monkey) do_monkey "$@" ;;
    logs)      do_logs "$@" ;;
    help|-h|--help)
        echo "Usage: $0 {subcommand} [args]"
        echo "  preflight : check the SDK, JDK, adb and the manifest"
        echo "  emulator  : start|stop [avd_name]"
        echo "  clean     : gradle clean"
        echo "  build     : [task=assembleDebug]"
        echo "  install   : install the debug APK on the attached device and grant the mic permission"
        echo "  monkey    : [package] [events]  random UI events, then check logcat for crashes (alias: test)"
        echo "  logs      : [--stream] | [output_path]"
        ;;
    *) die "Unknown command: $COMMAND" ;;
esac
