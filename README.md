# Wakelark

A hands-free Android voice client for Claude Code. A Python bridge in `server/` keeps one long-lived `claude -p` process per conversation (stream-json in and out), started in a working directory you choose, so the agent has your repo, files, CLAUDE.md and skills. The phone handles all the audio: on-device wake word (sherpa-onnx keyword spotting), speech-to-text through Android's SpeechRecognizer, and replies through Android TTS. Only text crosses the network, over HTTP on your LAN or a tailnet, so a weak cell signal is enough.

The default model is Haiku (`WAKELARK_MODEL`), which keeps long voice sessions from eating into a Claude subscription's usage limits; photo questions go to Sonnet. I built it for when my hands are busy: the workshop, the car, a job site.

Other agent CLIs (OpenAI's Codex CLI, Google's Gemini CLI) aren't supported yet. The bridge would need an adapter for each and I haven't written one since I only use Claude Code.

Download the signed APK from [Releases](https://github.com/filipvalica/wakelark/releases), or build it from source (Quick start, below).

## What it looks like

<img src="docs/images/chat.png" alt="Wakelark chat: a question about a scanned mower service quote, and the reply that names two items to skip and lists cheaper parts" width="420">

<img src="docs/images/menu.png" alt="Wakelark side menu: Chat, Alerts, Alarms and timers, Camera, Skills, Tasks, Settings, Help" width="220"> <img src="docs/images/settings.png" alt="Wakelark settings: permissions, assistant and server, wake word, conversation, sounds and voice, messages, phone commands" width="220"> <img src="docs/images/conversation.png" alt="Wakelark conversation settings: three patience levels with the exact pause lengths, and four ways to interrupt a reply" width="220">

## Read this first

You must run your own server. Wakelark has none. Use `server/` in this repo with Claude Code, or any backend that speaks the same `POST /v1/responses` API, reachable from the phone over your LAN or a tailnet. Cleartext HTTP is allowed so the app can reach it there; keep the server off the public internet. Setup and security notes: [server/README.md](server/README.md).

## What it does

- **Wake word, then conversation.** Say the wake phrase, talk, and hear the reply in your earbuds.
- **Assistant name.** The assistant is called Isaac by default, so the wake phrase is "Hey Isaac". Change the name in Settings, Assistant & server (or during setup) and the wake phrase follows: "Hey <name>". "Hey Isaac" was tuned on real recordings, so a new name can wake less reliably at first; the wake test in Settings shows how well it works.
- **Waits for you to finish.** Waits a moment after you stop talking before it sends (adjustable under Settings, Conversation). "Over over" sends at once.
- **Spoken status cues** ("Listening", "Thinking") or tones, your choice.
- **Photos.** Have it take a photo by voice, or attach one, then ask about it.
- **Text messages, handled on the phone.** Read aloud and answered by voice, sent only after a voice confirmation.
- **Typing.** The chat screen doubles as a normal text chat.
- **Timers, alarms and a stopwatch, handled on the phone.** "Set a timer for twenty minutes for the caulk", "wake me up at 6", "start the stopwatch", "lap". A finished timer is spoken, then rings until you answer it.
- **Alerts from your server.** A cron job, a backup script or Claude Code itself can send the phone a short alert. It's read aloud on a private headset or in the car, and the last week is on the Alerts screen. Setup: [server/README.md](server/README.md#alerts-optional).

## What the assistant can see

The phone sends your server a small state document, and Claude Code reads it when a request needs it. Settings, Privacy, controls it. On by default: what the phone did (the command name, the first words you said and the time, for "did you open it?"), which alarms and timers are set, and which settings are on (never the server address or token). Alerts from your server are always included. Off by default: contacts and messages. Location is not shared until you choose a mode.

## Quick start

Requirements: JDK 17 and the Android SDK (compile SDK 35). Builds for Android 8.0 (API 26) and newer on arm64. Anything not listed under Tested on is untested.

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
./gradlew testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/wakelark.apk
```

Without a signing file, `assembleRelease` builds an unsigned APK. Build details and signing: [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

Then on the phone:

1. Install the APK and grant microphone and notification permissions.
2. Open **Settings**, enter the **Server address** (`host:port` or a full URL, for example `http://your-server:8091`), and the API token if your server uses one.
3. Optional: open Settings, then **Permissions & access**, tap **Allow** on **Read and reply to messages** and switch the app on, to use the texts feature.
4. Tap **Armed** on the main screen to turn on voice mode, then say the wake phrase.

## Usage

Tuning lives in Settings: reply window, send wait, mic gain, wake-word sensitivity, TTS voice, speed and pitch, and how numbers are read aloud.

## Tested on

- Google Pixel 2, Android 11, with Claude Code.
- Samsung Galaxy S23, Android 17, with Claude Code.
- The Android emulator.

## Get help

Open an issue on GitHub. For security problems, see [SECURITY.md](SECURITY.md). This is a one-person project. Replies can be slow.

## For developers

- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md): where to start reading, build details, testing, test cards and test mode.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): components, the server API contract, and audio routing notes.
- [docs/SOUNDS.md](docs/SOUNDS.md): where each cue sound came from and its license, and how to regenerate them.
- [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md): the other bundled media and libraries (icons, wake phrase model) and their licenses.
- [claude/README.md](claude/README.md): what the app does versus what Claude does, and importable skills.
- [CONTRIBUTING.md](CONTRIBUTING.md) and [CHANGELOG.md](CHANGELOG.md).

## Third-party components

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 1.13.8 (Apache-2.0): on-device wake phrase spotting.
- Keyword model `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01` (Apache-2.0 for the model weights, see [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md)), in `app/src/main/assets/kws/`. Its `keywords.txt` holds the wake phrase tokenized several ways (spellings like "hey isaak" and "hey eye zick" catch more real pronunciations). To add a phrase, tokenize its spellings with `sherpa-onnx-cli text2token`, and add them to `keywords.txt`. Phrases for an assistant name you choose in Settings are generated from that name by `app/src/main/java/app/wakelark/wakeword/WakeKeywords.kt`.
- [Leaflet](https://leafletjs.com) 1.9.4 (BSD-2-Clause): the place picker, in `app/src/main/assets/picker/`.
- App icon: a lark in song, drawn for this project as vector drawables (same license as the app); see [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md).
- Cue sounds: generated by `tools/sounds/generate_cues.py` (CC0), plus two AOSP sounds (Apache-2.0). Every bundled file, with its source and license: [docs/SOUNDS.md](docs/SOUNDS.md) and [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md).

Third-party parts keep their own licenses, listed in [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md).

Made by Filip Valica

## License

Apache-2.0, see [LICENSE](LICENSE).
