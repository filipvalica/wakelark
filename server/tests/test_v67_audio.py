"""v67: audio files in the app's chat (GET /v1/audio, [[audio: <path>]] in the prompt)."""
import os

import pytest

from conftest import reconfigure


@pytest.fixture
def folder(br, tmp_path):
    root = tmp_path / "audio"
    (root / "pods").mkdir(parents=True)
    (root / "pods" / "prep podcast.mp3").write_bytes(b"ID3" + b"x" * 5000)
    (root / "notes.md").write_text("not audio")
    (tmp_path / "secret.mp3").write_bytes(b"outside")
    os.symlink(tmp_path / "secret.mp3", root / "link.mp3")
    reconfigure(br, audio_dir=root)
    return root


def test_off_by_default(br, server):
    status, _, _ = server.request("GET", "/v1/audio?path=pods/prep%20podcast.mp3")
    assert status == 404
    assert "[[audio:" not in br.voice_prompt()


def test_an_audio_file_in_the_folder_is_served(br, server, folder):
    status, raw, headers = server.request("GET", "/v1/audio?path=pods/prep%20podcast.mp3")
    assert status == 200 and raw.startswith(b"ID3") and len(raw) == 5003
    assert headers["Content-Type"] == "audio/mpeg"
    # absolute inside the folder works too
    status, _, _ = server.request("GET", "/v1/audio?path=" + str(folder / "pods" / "prep podcast.mp3").replace(" ", "%20"))
    assert status == 200


@pytest.mark.parametrize("path", ["../secret.mp3", "link.mp3", "notes.md", "pods/missing.mp3", "/etc/passwd", ""])
def test_nothing_outside_the_folder_or_not_audio(br, server, folder, path):
    status, _, _ = server.request("GET", "/v1/audio?path=" + path)
    assert status == 404


def test_the_prompt_names_the_tag_only_when_on(br, folder):
    p = br.voice_prompt()
    assert "[[audio: <path>]]" in p and str(folder) in p
