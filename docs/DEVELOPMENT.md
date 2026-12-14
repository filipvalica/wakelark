# Wakelark development

Notes for people who build, read or test the code. The quick start is in the [README](../README.md).

## How it fits together

```
  earbuds / phone mic
          |
   [ Android app ]  wake word, STT, TTS, cues, texts flow (all on device)
          |  HTTPS or HTTP over your LAN / tailnet
          |  POST /v1/responses   (OpenResponses-style, streamed as SSE)
          v
   [ your server ]  any backend that speaks the same API: an LLM gateway,
                    an agent framework, or a small bridge script
```

The app expects one endpoint, `POST /v1/responses`, that streams `response.created`, `response.output_text.delta` and `response.completed` events. Conversation continuity uses `previous_response_id`. `GET /health` is used for the connection indicator. The full contract, with examples, is in [ARCHITECTURE.md](ARCHITECTURE.md).

Keep the server off the public internet. A private network such as Tailscale is the simplest way to reach it from the phone; an optional API token is sent as `Authorization: Bearer <token>` if you set one.

The repo has three parts:

- **The app** (`app/`): listening, speaking and everything the phone can do on its own: timers, media, photos, camera mode, texts.
- **The server** (`server/`): a small bridge that connects the app to your own Claude Code, running in a folder you choose with your CLAUDE.md, skills and tools. Setup, config and security notes: [server/README.md](../server/README.md).
- **The Claude side** (`claude/`): what the app does versus what Claude does, and importable skills (take a note, add a task, set a reminder by voice, and "skill, <name>, ..." for any skill you have installed): [claude/README.md](../claude/README.md).

## Where to start reading

The app is one foreground service plus small pure-logic objects around it. Read in this order: `service/VoiceService.kt` (the conversation loop; start at its class comment), `api/AssistantApiClient.kt` (the one server call), `wakeword/` then `stt/` then `tts/` (listen, understand, speak), `commands/PhoneCommands.kt` (the list of things the phone answers itself), `texts/TextReplyFlow.kt` (the state machine that never sends without a spoken yes). Most packages hold one `*Command` (what the user says, pure and unit-tested) and one runner (what the phone does). `server/wakelark_bridge/bridge.py` is the server entry; its module docstring lists the endpoints and, below it, the modules.

Words used throughout: *directive* is a `[[do: ...]]` tag at the end of a reply that the phone runs; *follow-up window* is the time the mic stays open after a reply; *flow* is a multi-step on-phone exchange (text reply, call); *arm* means start a listener; *talk-over* is the user speaking while the assistant speaks; *look* is one camera frame sent to `/v1/look`.

## Build details

The first build downloads the sherpa-onnx library into `app/libs/` and checks its SHA-256.

The `release` build type in `app/build.gradle.kts` is signed only when a signing file exists: set `WAKELARK_SIGNING` to a properties file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword` (or put it at `~/.config/wakelark-signing/signing.properties`). With no signing file, `assembleRelease` builds an unsigned APK and logs a warning. An unsigned APK does not install until you sign it. Create your own keystore (`keytool -genkeypair -v -keystore my-release.jks -alias wakelark -keyalg RSA -keysize 2048 -validity 10000`), keep it outside the repository (`*.jks`, `*.keystore`, `*.pem` and `keystore.properties` are ignored), and sign with it before you hand an APK to anyone else. Phones refuse to update an app that is signed with a different key, so keep the keystore and its passwords safe.

Cleartext HTTP is allowed (`app/src/main/res/xml/network_security_config.xml`) so the app can reach a self-hosted server on a LAN or tailnet. Keep that server off the public internet.

### Optional build-time defaults

Install-specific values live in `local.properties`, which is gitignored. All are optional; a build without them has no server address and diagnostics upload off.

```properties
sdk.dir=/path/to/android-sdk
# Server address pre-filled in Settings
voice.serverUrl=http://your-server:8091
# Upload the in-app debug log to the server's /v1/diag (useful while testing)
voice.diagUpload=true
# Extra words for speech recognition to favour: names, places, product names
voice.sttVocabulary=Alice,Springfield,Acme
```

## Testing

Two checks run before an APK reaches a phone.

**Unit tests** (JVM, about a minute): `./gradlew testDebugUnitTest`. Pure helpers are table-tested. `DirectiveContractTest` reads every `[[do: ...]]` example the bridge prompts teach and fails when the phone has no handler for one.

**Emulator smoke test** (about 4 minutes): `tools/emu-smoke.sh`. It boots an x86_64 Android emulator without a window (an AVD named `wakelark-test`, or `--avd`/`EMU_AVD`; a Pixel profile with the API 34 x86_64 system image works; set `ANDROID_SDK_ROOT` and make sure KVM is usable), installs the app, grants the runtime permissions with `adb shell pm grant`, and runs it against `tools/stub_bridge.py`, a scripted bridge that answers with each `[[do: ...]]` form taught in `server/prompt/voice-prompt.md`. It fails on:

- a crash (`FATAL EXCEPTION`, uncaught exception) or an ANR
- a speech recognizer error before the recognizer was ready, or STT never ready
- the wake listener not armed within 60 seconds
- a Settings page that does not open
- no phone-state POST reaching the bridge
- a directive that does not end in exactly one `Directive` log line, `result kind=<kind> ok=<true|false> said="..."`, within 10 seconds, or that ends in the fallback

An emulator image has no speech recognizer and no TTS engine, so the test builds the `emulator` variant (`./gradlew assembleEmulator`): the debug build for x86_64 plus `app/src/emulator`, a broadcast receiver (`DebugHooks`, only the shell may send to it) that injects a wake, an utterance and a directive, and two stand-in speech services (`StubSpeech.kt`). None of it is in the debug APK or a release build: the debug APK stays arm64 only. Options: `--apk`, `--no-build`, `--avd`, `--port`, `--keep`, `--contract strict|warn|off`, `--budget`, `--out`. Exit 0 passes, 1 means a check failed, 2 means the environment could not run it (no SDK, AVD or KVM, or another emulator is already up; only one runs at a time).

**Test cards run by machines.** `tools/cards/emulator.yaml` is the emulator card. A card is a YAML file (format in `tools/cardlib.py`): each step says what is said and what to look for in the phone log (a `Directive` result kind, log lines, a spoken-reply pattern). Tests that need a person are not in this repo. The desk test rig (a real phone, a speaker and a microphone) is private and not part of this repository. The emulator rig runs the card:

- `tools/emu-card.sh tools/cards/emulator.yaml [--only id,id] [--hostmic] [--bridge-url URL]`: the emulator (one at a time), the stub bridge or a real bridge you started, the recognizer stand-in saying each step's words. Report: `<out>/card-report.jsonl`, one line per step, then a summary line. `tools/emu_card.py plan --card ...` lists what runs where, without booting anything. Only one run per device at a time: it and `tools/emu-smoke.sh` take a lock in `tools/device-lock.sh` and exit 2 naming the holder when the device is busy.

While a card runs, the phone shows a Pass, Fail, Skip notification (`testmark/` package) so a mark is a tap, and each mark carries the log findings for its step's time window.

**Test mode for a desk rig.** A rig that drives a real phone over adb can switch on a test mode so its turns are told apart from real ones. Only the adb shell can reach it: the receiver (`testmode/TestModeReceiver`) requires the DUMP permission, which the shell holds and ordinary apps do not, it has no intent filter, and nothing on screen or in Settings sends to it. It changes nothing about how the app listens, hears, waits or speaks (no wake word skipped, no injected speech or text, no timing, gain or volume change), except `private-on`, which lets private replies be read aloud on the speaker for that run, and two wake-over-reply experiments: `reply-clips-on` uploads the audio of a listener over a reply that heard no wake (kind `reply-miss`, kept by the bridge under the wake clip folder's `test/`), and `plain-reply-mic-on` makes that listener use the plain mic instead of the echo-cancelled one on the speaker. Both are off unless the rig sends them and end with test mode. It adds a run id, a state readout and a few controls, and shows a small TEST label on the main screen. Test mode is held in memory only: it ends after 30 minutes, or when the app process restarts.

```
R="adb shell am broadcast -n app.wakelark/.testmode.TestModeReceiver -a app.wakelark.TEST_MODE"
$R --es cmd on --es run RUN_ID     # run id: 1 to 40 of letters, digits, . _ -
$R --es cmd state                  # the readout; also works while test mode is off
$R --es cmd new                    # new conversation (what Settings, New session does)
$R --es cmd voice-off              # voice mode off, so clips can be auditioned without waking the app
$R --es cmd voice-on
$R --es cmd private-on             # the speaker counts as private until test mode ends; says "Rig test with private replies starting." first
$R --es cmd reply-clips-on         # a listener over a reply that hears no wake uploads its audio, one clip per "Reply mic, no wake" line
$R --es cmd plain-reply-mic-on     # the listener over a reply on the speaker uses the plain mic (no echo cancelling)
$R --es cmd profile --es arg cad       # what a tap on the Skills screen does; --es arg "" for none
$R --es cmd set --es arg silence_timeout_seconds=20   # one setting the voice service reads, typed like its stored value
$R --es cmd tasks --es arg off          # what the Tasks section sees from the server: off (disabled), old (no such route) or on
$R --es cmd part --es arg "rig-test/rig-cube.png | rig-test/rig-cube.stl"   # a /part card, as a reply would add
$R --es cmd off
```

Every command answers with one line of JSON as the broadcast result, printed by `am` as `data="{...}"`: `build`, `conversation` (the id the next message continues, or `none`), `session` (`idle`, `listening`, `processing`, `speaking`, `error`), `last_result` (the last `Directive` result line), `test_mode` and `run_id`, `voice_mode`, `remaining_s` (seconds until the auto-off), and `error` when a command was refused. The text between the first `data="` and the last `"` is the JSON. The controls (`new`, `voice-on`, `voice-off`, `profile`, `set`, `part`) are refused while test mode is off. `set` only changes a setting the phone already stores, never the server address or token, and writes it the way a slider does, so the voice service logs `Settings applied: <keys>` about half a second later. A skill shows in the log as `Profile on: <name>`, and its end as `Profile off (new session)` or `Profile off (ended by the server)`. Voice mode is the app's own stored setting, so it stays where the rig left it after test mode ends.

While test mode is on, every message to the bridge carries `x-test-run: RUN_ID` and so does every wake clip upload, and the phone log has a `TestMode` line for each change and a "labelled test run=" line for each message and clip. For the rig, the bridge also answers `GET /v1/viewer` with the 3D viewer's state (`running`, `idle_s`, `stops_in_s`), and a test alert can be posted to `POST /v1/alerts/post`; the phone logs which sources arrived (`N alert(s) arrived (...)`), so a filtered line is one that never shows there. Both bridges record it: a turn in `turns.jsonl` gets `"test": true` and `"test_run"`, and the wake clip index line carries the run id.
