"""v71: the 3D viewer on demand (POST /v1/viewer, GET /v1/image, the idle reaper) and the part card's prompt rule."""
import socket
import stat
import sys
import time

import pytest

from conftest import reconfigure
from wakelark_bridge import cadviewer


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@pytest.fixture
def cad(br, tmp_path):
    '''A stand-in for the CAD venv's python: "-m ocp_viewer --port N" listens on N; "-c <script> ..." records its arguments.'''
    root = tmp_path / "cad"
    (root / "part").mkdir(parents=True)
    (root / "part" / "lever.stl").write_bytes(b"solid x")
    (root / "part" / "lever.png").write_bytes(b"\x89PNG" + b"x" * 100)
    (root / "part" / "notes.md").write_text("no")
    (tmp_path / "secret.stl").write_bytes(b"outside")
    fake = tmp_path / "fakepy"
    fake.write_text(f'''#!{sys.executable}
import socket, sys, time
if sys.argv[1] == "-m":
    s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", int(sys.argv[sys.argv.index("--port") + 1]))); s.listen(5); time.sleep(600)
else:
    open("{tmp_path}/loads.txt", "a").write(" ".join(sys.argv[3:]) + "\\n")
''')
    fake.chmod(fake.stat().st_mode | stat.S_IEXEC)
    port = free_port()
    reconfigure(br, viewer_python=fake, cad_dir=root, viewer_port=port, viewer_idle_minutes=15)
    yield root
    cadviewer.stop_proc()


def test_off_by_default(br, server):
    assert server.request("POST", "/v1/viewer", {"path": "a.stl"})[0] == 404
    assert server.request("GET", "/v1/image?path=a.png")[0] == 404
    assert "[[model:" not in br.voice_prompt()


def test_starts_loads_and_returns_the_url_for_the_host_the_phone_used(br, server, cad, tmp_path):
    status, raw, _ = server.request("POST", "/v1/viewer", {"path": "part/lever.stl"}, headers={"Host": "10.0.0.5:8091"})
    assert status == 200
    import json
    out = json.loads(raw)
    assert out["url"] == f"http://10.0.0.5:{br.CFG.viewer_port}/viewer" and out["model"] == "lever.stl"
    assert (tmp_path / "loads.txt").read_text().split() == [str(cad / "part/lever.stl"), str(br.CFG.viewer_port), "import_stl", "lever"]
    # a second call reuses the running viewer
    pid = cadviewer._proc.pid
    assert server.request("POST", "/v1/viewer", {"path": "part/lever.stl"})[0] == 200
    assert cadviewer._proc.pid == pid


def test_no_path_just_starts_it(br, server, cad):
    assert server.request("POST", "/v1/viewer", {})[0] == 200
    assert cadviewer._listening(br.CFG.viewer_port)


@pytest.mark.parametrize("path", ["../secret.stl", "part/notes.md", "part/missing.stl", "/etc/passwd"])
def test_nothing_outside_the_folder_or_not_a_model(br, server, cad, path):
    assert server.request("POST", "/v1/viewer", {"path": path})[0] == 404
    assert cadviewer._proc is None


def test_a_viewer_that_dies_is_a_502(br, server, cad, tmp_path):
    bad = tmp_path / "badpy"
    bad.write_text("#!/bin/sh\nexit 1\n")
    bad.chmod(0o755)
    reconfigure(br, viewer_python=bad)
    assert server.request("POST", "/v1/viewer", {})[0] == 502


def test_image_served_inside_the_folder_only(br, server, cad):
    status, raw, headers = server.request("GET", "/v1/image?path=part/lever.png")
    assert status == 200 and raw.startswith(b"\x89PNG") and headers["Content-Type"] == "image/png"
    for bad in ("../secret.stl", "part/lever.stl", "part/notes.md", ""):
        assert server.request("GET", "/v1/image?path=" + bad)[0] == 404


def test_reaper_stops_it_after_the_idle_time_unless_a_browser_is_connected(br, server, cad, monkeypatch):
    server.request("POST", "/v1/viewer", {})
    t = cadviewer._last_used
    assert not cadviewer.reap(br.CFG, now=t + 14 * 60)
    monkeypatch.setattr(cadviewer, "_browser_connected", lambda port: True)
    assert not cadviewer.reap(br.CFG, now=t + 20 * 60)  # someone is looking: the clock restarts
    monkeypatch.setattr(cadviewer, "_browser_connected", lambda port: False)
    assert not cadviewer.reap(br.CFG, now=t + 34 * 60)
    assert cadviewer.reap(br.CFG, now=t + 36 * 60)
    time.sleep(0.2)
    assert not cadviewer._listening(br.CFG.viewer_port) and cadviewer._proc is None


def test_prompt_carries_the_card_and_approve_rules(br, cad):
    text = br.voice_prompt()
    assert "[[model: <stl or step path>]]" in text and "[[image: <png path>]]" in text and "approve" in text


def test_status_says_whether_it_runs_and_when_the_idle_stop_comes(br, server, cad):
    '''GET /v1/viewer is the test rig's view of the idle stop.'''
    import json
    off = json.loads(server.request("GET", "/v1/viewer")[1])
    assert off == {"enabled": True, "running": False, "idle_s": 0, "stops_in_s": None}
    server.request("POST", "/v1/viewer", {})
    on = cadviewer.status(br.CFG, now=cadviewer._last_used + 60)
    assert on["running"] and on["idle_s"] == 60 and on["stops_in_s"] == 14 * 60
    cadviewer.stop_proc()
    assert json.loads(server.request("GET", "/v1/viewer")[1])["running"] is False
