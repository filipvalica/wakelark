# Sourced by emu-smoke.sh and desk-loop.sh: one run per device at a time, without asking another session.
#   device_lock emulator|pixel   takes the lock or exits 2 naming who holds it. The lock is a flock on fd 9, so it is
#                                released when the run's process ends, crash or not; the holder file is only for the message.
LOCK_DIR=${WAKELARK_LOCK_DIR:-${TMPDIR:-/tmp}/wakelark-locks}
device_lock() {
  mkdir -p "$LOCK_DIR"
  exec 9>"$LOCK_DIR/$1.lock"
  if ! flock -n 9; then
    echo "$(basename "$0"): the $1 is busy: $(cat "$LOCK_DIR/$1.holder" 2>/dev/null || echo 'another run') (exit 2, try again when it ends)" >&2
    exit 2
  fi
  echo "pid $$ since $(date '+%H:%M:%S'): $(basename "$0") $*" > "$LOCK_DIR/$1.holder"
}
