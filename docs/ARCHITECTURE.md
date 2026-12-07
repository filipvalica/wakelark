# Architecture

Wakelark splits a voice assistant in two. Everything to do with sound runs on the phone; everything to do with thinking runs on a server you control. The two talk over one streaming HTTP endpoint.

## Components (Kotlin, `app/src/main/java/app/wakelark/`)

| Package | Role |
|---|---|
| `service/VoiceService` | Foreground service that owns the conversation loop: wake word, listen, decide the utterance is finished, send, speak the reply, listen for a follow-up, return to the wake word after silence. |
| `service/HeldReply` | Keeps a reply for later: the sentences not yet said when it was interrupted, picked up again where it stopped or moved with "go back" and "skip ahead". |
| `service/BargeIn` | Keeps the wake listener on while the assistant thinks or talks, so the wake phrase or a talk-over is heard. |
| `service/TalkOver` | Acts on the user speaking over a reply: holds the rest, stops the voice, and handles a heard "stop". |
| `service/SleepTimerRunner` | Runs the sleep timer rules: restarts the count on activity and turns voice mode off when the time is up. |
| `service/IdleLinkHold` | Holds the Bluetooth voice link after a conversation and while idle, and lets it go while music plays. |
| `service/CallHold` | Handles a phone call during a conversation: holds the reply, stops the mic and voice, and asks afterwards whether to carry on. |
| `service/CallVoice` | Calls and texts by voice, and the announcement of an incoming call. |
| `service/ProcessingTick` | While a reply is on its way: the soft thinking tick, and once the "still working" line. |
| `service/Conversation` | The per-conversation state VoiceService and its helpers share: what is in flight, the follow-up window, the held reply, the pending question. |
| `service/PowerHolds` | The partial wake lock that keeps the mic alive while armed, and the dim screen hold while charging. |
| `service/ServiceForeground` | The foreground notification and service types (microphone, plus camera and location when granted). |
| `wakeword/` | `KwsWakeWordEngine` (default): an on-device keyword-spotting model (sherpa-onnx) reading the microphone through `AudioRecord`, so it takes no audio focus and other audio keeps playing. `SpeechRecognizerWakeEngine`: the fallback, matching the wake phrase in Google speech recognition results; it allows any phrase but pauses other audio each time it re-arms. A Settings switch picks one. |
| `stt/` | Google `SpeechRecognizer` wrapper. Banks partial results (Google resets them mid-session), restarts the final-result grace period when speech resumes, and passes vocabulary hints (`SttVocabulary`). |
| `stt/UtteranceHeuristics` | Decides whether a result sounds unfinished ("and then...") so the app waits for more instead of sending half a thought. |
| `tts/` | Android `TextToSpeech` wrapper that speaks a streamed reply sentence by sentence, plus the text clean-up that makes replies speakable (markdown stripped, digit IDs read as digits). |
| `audio/` | Headset routing. `ConversationAudio` holds the Bluetooth call link for the length of a conversation and keeps it warm; `SpokenCues` synthesizes the "Listening" and "Thinking" cues once and plays them like tones; `CuePlayer` plays a cue at the cue volume. |
| `api/` | `AssistantApiClient` (the request and SSE stream), `ConnectionMonitor` (health pings for the status line), retry and reconnect policies. |
| `texts/` | `MessageListener` reads message notifications that have a Reply action and replies through that action; `TextReplyFlow` is the pure state machine that never sends without a spoken yes. |
| `media/` | `MediaCommand` matches short spoken commands (pause, play, skip, cancel) on the phone; `MediaControl` sends them to the active media session, read through the notification-listener grant, with a media key as the fallback. |
| `timers/` | `TimerCommand` parses timer phrases (pure, unit-tested); `TimerManager` keeps timers in preferences, fires them with exact alarms (`USE_EXACT_ALARM`), shows countdown notifications and reschedules after a reboot. `TimerVoice` answers timer and reminder commands and speaks a finished timer, repeating it twice more, 45 seconds apart, if unanswered, then stopping. |
| `camera/` | Voice photos (`VoicePhoto`, `PhotoCommand`) and camera mode: `CameraActivity` shows the back camera (CameraX `LifecycleCameraController` + `PreviewView`) and freezes on the answered frame with `LookOverlayView` drawing the boxes. By voice: `PhotoRunner` (photos and "take a look at this"), `LookRunner` (camera mode, looks and the look queue) and `WatchRunner` (watch mode remarks). The rules are pure and unit-tested: phrases (`CameraModeCommand`), the answer contract (`LookAnswer`), frame-to-screen mapping (`FrameMapping`), one frame in flight (`LookQueue`), sharpest recent frame (`FrameSelector`) and sizes and close-up crops (`LookFrames`). Watch mode and live boxes (also pure and unit-tested): the change gate (`WatchGate`), heat and interval rules, the remark limiter and session counters (`WatchPolicy`), luma grids from the camera's Y plane (`LumaGrid`) and the template-matching box follower (`BoxTracker`). |
| `ui/` | Chat screen, chat history (kept on the phone), help screen. |
| `settings/` | Settings screen and encrypted preferences. `SettingsVoice`: reply length, "set X to Y" and "open the X setting" by voice. |
| `diag/` | Optional upload of the in-app log to the server, for troubleshooting. Off by default. |
| `alarms/` | Spoken alarms and the ring screen. |
| `alerts/` | Alerts from the server: poll, list, notify. `AlertVoice` reads one aloud when the moment allows and takes a spoken answer. |
| `button/` | Earbud or car voice button. |
| `calendar/` | Spoken calendar questions. |
| `calls/` | Phone calls and texts by voice. `CallFlow` decides, `Dialer` acts. |
| `commands/` | Which phone command claims an utterance, and the switchable list of commands. |
| `flashlight/` | Flashlight by voice. |
| `location/` | Location modes, the location header and the fixed-place picker. `LocationVoice`: the spoken lines when no fix can be had. |
| `navigation/` | Maps and "nearest X"; `NavigationVoice` says the line, then opens Maps. |
| `parking/` | Remember and find the car; `ParkingVoice` is the spoken side. |
| `play/` | Play music, open apps. |
| `screenshot/` | Screenshots through the accessibility service; `ScreenshotRunner` is "take a screenshot" by voice. |
| `setup/` | Guided setup and just-in-time permissions (`PermissionAsk`). |
| `state/` | The phone-state document sent to the server. |
| `testmark/` | Test hooks for the desk test rig, a private rig that is not part of this repository. |
| `testmode/` | Test hooks for the desk test rig, a private rig that is not part of this repository. |
| `util/` | Log buffer and logger, pending photo attachments, build label. |
| `volume/` | Volume by voice. |

## Server (Python, `server/wakelark_bridge/`)

| Module | Role |
|---|---|
| `__init__.py` | Package marker and version string. |
| `__main__.py` | Entry point. Runs the bridge; `--check` validates the config and exits; `setup` runs one-time setup. |
| `alerts.py` | Alerts for the phone from the computer's own scripts, picked up by the app. Its sources are optional and set in `.env`. |
| `bridge.py` | The bridge itself. Turns each utterance into a turn in a persistent Claude Code session in the working directory you choose. |
| `cadviewer.py` | Runs the 3D model viewer only while someone looks at a model. `POST /v1/viewer` starts it and loads one model; it stops after an idle time. |
| `claude_cli.py` | How the bridge runs Claude Code, including the long-lived voice session process. |
| `config.py` | Configuration from one `.env` file. Every key is optional. |
| `confirm_gate.py` | Optional Claude Code PreToolUse hook that blocks changes until the user says yes. |
| `corrections.py` | Optional hook that fixes known speech-to-text mishears, from a JSON file, before Claude sees the words. |
| `inbox.py` | The phone's messages and the notes the bridge adds to a turn from outside text. |
| `locationresolve.py` | Decides where a lookup such as weather or "nearest X" happens, from the phone's location mode. |
| `look.py` | Camera mode (`POST /v1/look`) and the photos attached to a turn. |
| `phoneget.py` | The `get` command: what the assistant reads from a phone's stored state, the alerts outbox and the phone's log. |
| `phones.py` | One token per phone. |
| `phonestate.py` | Keeps the phone's state, sent with `POST /v1/state`, as a file instead of on every turn. |
| `placetime.py` | The time answer when a fixed place is set. |
| `replylength.py` | Turns the app's reply length setting into a rule for each length. |
| `setup_cmd.py` | One-time setup. Checks Claude Code, writes `.env` and installs the systemd user unit. |
| `skillroute.py` | Skills by voice. Resolves the spoken skill name on the server. |
| `tasks.py` | Tasks for the phone's Tasks screen and the voice decisions round, from a plug-in source. |
| `turn_tags.py` | The short tags added to a turn from the app's request headers (live timers, switched-off phone commands, server-kept reminders, time, unit and reply length preferences). Each header is parsed strictly. |
| `turntext.py` | Removes spoken repeats, such as a lead-in said before a tool call and repeated in the answer. |
| `weather.py` | Weather from free sources that need no key. Also runs as a script. |
| `writemode.py` | Write mode and the undo window, from the `x-write-mode` header. |

## Server API

The app needs one endpoint. Any backend can implement it: a gateway in front of a hosted model, an agent framework, or a short script that relays to a model's own API.

### `POST /v1/responses`

Request headers:

- `Content-Type: application/json`, `Accept: text/event-stream`
- `Authorization: Bearer <token>`, only when an API token is set in Settings
- `x-app-version: <version>`, the app's build label, so the server can log or announce it
- `x-app-mode: voice` when the reply will be spoken, so the server can shape it for listening

Request body:

```json
{
  "model": "default",
  "input": "what's the torque spec for the rear axle nut",
  "stream": true,
  "user": "android-voice:5f0c...",
  "previous_response_id": "resp_abc123"
}
```

- `user` is a stable random id per install. It changes when the user taps **New session**.
- `previous_response_id` is the `id` from the last completed response. Omit it to start a new conversation. A server that keeps its own session state can use this id as the session key.
- With a photo attached, `input` is an array in the OpenResponses form: one `input_text` part and up to three `input_image` parts carrying `data:image/jpeg;base64,...` URLs (JPEG, long side at most 2576 px).

Response: `text/event-stream`, with these events in order:

```
event: response.created
data: {"type":"response.created","id":"resp_abc124"}

event: response.output_text.delta
data: {"type":"response.output_text.delta","delta":"Two hundred "}

event: response.output_text.delta
data: {"type":"response.output_text.delta","delta":"foot-pounds."}

event: response.completed
data: {"type":"response.completed","id":"resp_abc124"}
```

On failure, send `response.failed`; the app ends the turn and shows an error. The `delta` may also be an object in the OpenAI Responses form (`content[0].text`); both are accepted.

### `POST /v1/look` (camera mode)

One camera frame and the user's words, answered on its own, outside the voice conversation, so images never pile up in it. Request:

```json
{"session_id": "<id from response.created, or null>", "image": "<base64 JPEG>", "width": 1024, "height": 768,
 "mode": "find", "question": "which of these is best for the lawn", "context": "user: ...\nassistant: ...",
 "crop": {"image": "<base64 JPEG close-up>", "box": [x1, y1, x2, y2]}}
```

`crop` is only present on a close look; its `box` is where the close-up sits on the main image. Reply (HTTP 200):

```json
{"say": "The left one.", "boxes": [{"label": "pick", "box": [212, 140, 398, 610], "confidence": 0.8}],
 "arrow": {"from": [512, 700], "to": [305, 375]}, "request": null, "crop": null}
```

A burst look (the user pans along a shelf) sends `"images": [<1 to 4 base64 JPEGs of one scene, same size>]` instead of `image`, and each box also carries `"frame"`, the picture it is on, counted from 1. `say` is at most two spoken sentences; the rest of the answer is in `"detail"`, shown in the chat under the answer and never spoken. Each box has a `"role"`: `pick` (drawn green), `avoid` (red) or `other` (amber, the default). After a burst the server never answers `closer` or `zoom_to`.

All coordinates are pixels on the picture the box's frame names (the main image for a single look). `request` is `closer`, `hold_still`, `turn_light_on`, `ask_assistant` (the words were not about the view, so the app sends them as a normal turn) or null. The app drops boxes outside the frame, keeps at most six and draws those under 0.5 confidence dashed. Any non-2xx reply is spoken as a short failure line (504 as "took too long").

**Watch mode.** The same endpoint with `"mode": "watch"`, `"question": ""` and optionally `"quiet": true`: a frame the phone's change gate chose, not one the user asked for. The server uses `WAKELARK_WATCH_MODEL` (default `haiku`) and a prompt whose default answer is silence. Reply with nothing to say: `{"say": "", "speak": false, "boxes": [], ...}`; the frame is not saved and no note goes to the conversation. Otherwise the reply is as above with `"speak": true`. Both carry `cost_usd`, which the app adds to its session counters.

### `POST /v1/warm` (optional)

Sent when the app starts, voice mode is switched on, or the connection comes back, at most once a minute. Body: `{"previous_response_id": "<id>"}` or `{}`. The server starts the assistant process for that conversation (or a spare one for the next new conversation) so the first reply is not the slow one, and answers `{"ok": true, "state": "started"}`. States: `started`, `running`, `spare`, `busy`, `recent`. A server without this route is fine: the app ignores any failure.

### `GET /health`

Any 2xx response means connected. The latency shown in the status line is this request's round trip.

### `POST /v1/diag` (optional)

When **Send debug log to server** is on, the app posts new log lines after each turn and every 20 seconds:

```json
{"reason": "periodic", "lines": ["2026-01-01T12:00:00.000 I [VoiceService] ..."]}
```

The log can include what the user said, so the setting is off by default and the server should treat the data accordingly.

## Design notes

- **Sound stays on the phone.** Only text crosses the network, which keeps latency and bandwidth low and lets the app work over a weak connection.
- **Text messages stay on the phone by default.** The texts flow is decided on the device, word for word, so the model never chooses what is sent. With Settings, "Share incoming messages with the assistant" off (the default), the server never sees message content and the assistant cannot answer about texts. "When I ask" keeps the last 24 hours on the phone and sends the matching messages with a question about them, one turn at a time (texts/LocalInbox, texts/MessageQuestion); the server shows them to the model and does not store them. "Always share" uploads each message at arrival to a 24-hour store on the server (texts/InboxUploader).
- **Spoken replies are short by design.** The server is expected to keep voice replies brief and free of tables or long numbers; the app's TTS clean-up handles what slips through.
- **Other audio.** Waiting for the wake word takes no audio focus, so music and audiobooks play on. During a conversation the app takes transient focus, so the player pauses and resumes by itself when the conversation ends. Google speech recognition takes focus every time it starts listening, which is why it is not used as the default wake listener.
- **Earbud routing is the hard part.** Bluetooth headsets switch between a call profile (microphone, lower quality) and a media profile. The app holds the call link for the whole conversation, re-claims it if another app takes it, and streams silence so the link does not doze and clip the start of each reply. Cues use the media audio usage, because notification-style sounds are muted when the ringer is off.
- **Install-specific values stay out of the source.** The default server address, diagnostics default and extra STT vocabulary come from the gitignored `local.properties` (see the README).

## Tests

`./gradlew testDebugUnitTest` runs the JVM unit tests: URL resolution, utterance heuristics, the texts state machine (including "nothing sends without a yes"), TTS clean-up, SSE parsing, the streaming speech pipeline and camera mode's rules.
