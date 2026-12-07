"""
The 3D model viewer on demand: the OCP CAD viewer runs only while someone looks at a model.

POST /v1/viewer starts it when it is not running, loads one model file, and returns its URL for the app's
WebView. The reaper stops it after WAKELARK_VIEWER_IDLE_MINUTES with no request and no browser connected.
Off unless WAKELARK_VIEWER_PYTHON (a Python with ocp_vscode and build123d) and WAKELARK_CAD_DIR are set.
"""
import logging
import os
import signal
import socket
import subprocess
import threading
import time
from pathlib import Path

log = logging.getLogger("wakelark-bridge")

MODEL_TYPES = {".stl": "import_stl", ".step": "import_step", ".stp": "import_step", ".brep": "import_brep"}
IMAGE_TYPES = {".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".webp": "image/webp"}
LOAD_SCRIPT = ("import sys, build123d; from ocp_vscode import show; p = sys.argv[1]; "
               "show(getattr(build123d, sys.argv[3])(p), names=[sys.argv[4]], port=int(sys.argv[2]))")

_lock = threading.Lock()
_proc: subprocess.Popen | None = None
_last_used = 0.0


def enabled(cfg) -> bool:
    return cfg.viewer_python is not None and cfg.cad_dir is not None


def _listening(port: int) -> bool:
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.5):
            return True
    except OSError:
        return False


def _browser_connected(port: int) -> bool:
    """True when a client other than this machine holds a connection to the viewer (the phone's open page)."""
    try:
        out = subprocess.run(["ss", "-Htn", "state", "established", f"( sport = :{port} )"], capture_output=True,
                             text=True, timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return False
    return any(len(f) >= 4 and not f[3].startswith(("127.", "[::1]", "::1")) for f in map(str.split, out.splitlines()))


def ensure_running(cfg) -> bool:
    """Start the viewer when it is not up; True when it answers. Caller holds _lock."""
    global _proc
    if _listening(cfg.viewer_port):
        return True
    if _proc is not None and _proc.poll() is None:
        stop_proc()
    cfg.log_dir.mkdir(parents=True, exist_ok=True)
    with (cfg.log_dir / "viewer.log").open("ab") as out:
        _proc = subprocess.Popen([str(cfg.viewer_python), "-m", "ocp_viewer", "--host", "0.0.0.0", "--port", str(cfg.viewer_port)],
                                 stdout=out, stderr=out, stdin=subprocess.DEVNULL, start_new_session=True)
    for _ in range(60):
        if _listening(cfg.viewer_port):
            return True
        if _proc.poll() is not None:
            break
        time.sleep(0.25)
    log.warning("viewer did not start, see viewer.log")
    stop_proc()
    return False


def stop_proc() -> None:
    global _proc
    p, _proc = _proc, None
    if p is not None and p.poll() is None:
        try:
            os.killpg(p.pid, signal.SIGTERM)
            p.wait(timeout=5)
        except (OSError, subprocess.TimeoutExpired):
            p.kill()
            p.wait()


def open_model(cfg, model: Path | None, host: str) -> tuple[int, dict]:
    """(status, json) for POST /v1/viewer. [model] is already checked to be inside cad_dir."""
    global _last_used
    with _lock:
        if not ensure_running(cfg):
            return 502, {"error": "the viewer did not start"}
        _last_used = time.time()
        if model is not None:
            try:
                r = subprocess.run([str(cfg.viewer_python), "-c", LOAD_SCRIPT, str(model), str(cfg.viewer_port),
                                    MODEL_TYPES[model.suffix.lower()], model.stem],
                                   capture_output=True, text=True, timeout=90)
            except subprocess.TimeoutExpired:
                return 502, {"error": "loading the model timed out"}
            if r.returncode:
                log.warning("viewer load failed: %s", (r.stderr or "").strip()[-300:])
                return 502, {"error": "the viewer could not load that model"}
        _last_used = time.time()
    return 200, {"ok": True, "url": f"http://{host}:{cfg.viewer_port}/viewer", "model": model.name if model else None,
                 "idle_minutes": cfg.viewer_idle_minutes}



def status(cfg, now: float | None = None) -> dict:
    """GET /v1/viewer, for the test rig: whether this bridge's viewer runs and how long until the idle stop."""
    now = time.time() if now is None else now
    with _lock:
        running = _proc is not None and _proc.poll() is None
        idle = max(0.0, now - _last_used) if running else 0.0
    return {"enabled": enabled(cfg), "running": running, "idle_s": round(idle),
            "stops_in_s": max(0, round(cfg.viewer_idle_minutes * 60 - idle)) if running else None}


def reap(cfg, now: float | None = None) -> bool:
    """Stop the viewer this bridge started when it has been idle too long and nobody is connected. True when stopped."""
    global _last_used
    now = time.time() if now is None else now
    with _lock:
        if _proc is None or _proc.poll() is not None:
            return False
        if _browser_connected(cfg.viewer_port):
            _last_used = now
            return False
        if now - _last_used < cfg.viewer_idle_minutes * 60:
            return False
        stop_proc()
    log.info("viewer stopped after %d idle minutes", cfg.viewer_idle_minutes)
    return True
