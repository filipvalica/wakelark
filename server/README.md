# Server: connect Wakelark to your own Claude Code

This folder is the server half of Wakelark. It is a small bridge that runs on your computer, listens for the phone, and turns each thing you say into a turn in a Claude Code session running in a folder you choose. That session has the same CLAUDE.md, skills, settings and tools as running `claude` in that folder yourself, so the assistant on your phone knows what your Claude Code knows and can do what it can do.

The phone does the listening and the speaking. The bridge does no speech work; it passes text in and streams text back.

## What you need

- **Claude Code**, installed: `claude` must work in a terminal on this machine. Either sign in to it with your own Claude account, or give the bridge an Anthropic API key (see [Terms and your account](#terms-and-your-account)). The bridge needs nothing else from you.
- **Python 3.11 or later.** Only the standard library is used; there is nothing to `pip install`. `python3 --version` tells you which you have; an older one stops with a message saying so.
- **Linux or macOS.** The bridge is a plain Python program; the automatic service install is for Linux (systemd).
- **A network path from the phone to this machine.** [Tailscale](https://tailscale.com) is the recommended one: install it on the computer and the phone, and the phone can reach the computer's Tailscale address from anywhere, with nothing open to the internet. A home Wi-Fi address also works while the phone is on that Wi-Fi.

## Quick start

1. Get the repo onto the computer that runs Claude Code, and go to this folder: `cd server`.
2. Run the one-time setup: `python3 -m wakelark_bridge setup`. It checks that Claude Code is installed and signed in (or that you gave an API key), asks a handful of questions (address, port, the folder Claude works in, your name, where notes go), writes `.env` readable only by you, copies the note-taking skill into that folder when you set a notes folder, installs the systemd user unit with the right paths, and prints the address and token to enter in the app. Press Enter to take a suggested answer; a new random token is made for you.
3. Allow the tools you want the voice session to use without asking (see [Permissions](#permissions)), then check: `python3 -m wakelark_bridge --check`.
4. Start it: `python3 -m wakelark_bridge`, or let the service do it (setup offers to enable it; see [Run it as a service](#run-it-as-a-service)).
5. On the phone, open the app's guided setup, enter the address and the token setup printed, and say the wake phrase.

The main screen shows "Server connected" once the phone can reach `/health`. If it does not, check that the phone can reach the address at all (open `http://<address>:<port>/health` in the phone's browser; with a token set it answers `unauthorized`, which still proves the path works).

Prefer to do it by hand? Copy `.env.example` to `.env`, edit it, and run `python3 -m wakelark_bridge --check`. `setup` is also scriptable: `python3 -m wakelark_bridge setup --non-interactive --bind <address> --workdir <folder>` (see `setup --help` for every flag).

## Where settings live

Two places, with one rule: the server's `.env` holds what belongs to the machine; the app holds what you change on the go and sends it with each request.

| Server `.env` (one-time setup) | App Settings (sent per request) |
|---|---|
| address, port, access token | assistant name |
| Claude Code folder, model, voice prompt, how Claude signs in | message sharing: off, when I ask, always |
| notes folder and style | which phone commands are off |
| log folder, retention, app download path | sounds, wake settings |
| optional hooks | writes: confirm first, or write with an undo window (sent as `x-write-mode`) |

The token is entered in both places and never goes in the repo.

## Skills by voice and notes

Say "skill, my coach, how do I start" or "use the take a note skill, buy milk". The bridge lists the user-invocable skills it can see (`<workdir>/.claude/skills` and `/commands`, `~/.claude`, `WAKELARK_SKILL_DIRS`, installed plugins), matches the spoken name (spaces, hyphens and case ignored, so "my coach" is `mycoach`), and sends `/<skill> <message>` into the session. Two close matches get "Did you mean A or B?" and your next words answer it; no match gets "I did not find a skill called X. The closest are ...". Turn it off with `WAKELARK_SKILLS_BY_VOICE=off`. The matcher is `wakelark_bridge/skillroute.py`.

**Profiles.** Each skill is also a profile: the skill plus a model, from the skill's frontmatter `model:` or `WAKELARK_SKILL_MODEL`. `GET /v1/profiles` returns `[{"name", "description", "model"}]` (an empty list when skills by voice is off) so the app can show a picker; the app picks one by sending `"metadata": {"profile": "<name>"}` on a turn. By voice or by the picker, the conversation then runs on the profile's model (switched on the live process with a `set_model` control request, else a respawn with `--resume --model`) until you say "back to normal", the idle time above passes, or a new conversation starts. While one is active, replies carry the header `x-wakelark-profile` and `metadata.profile` on the response object. Every turn in `turns.jsonl` records its `model` (and `profile`).

The [takeanote skill](../claude/skills/takeanote/SKILL.md) files notes, tasks and phone reminders. Notes go to `WAKELARK_NOTES_DIR` in the `WAKELARK_NOTES_STYLE` you chose. The app's write setting decides whether it asks first ("File this under garden?") or files at once and gives an undo window ("Say undo within 10 seconds to undo"). The bridge keeps the last write undoable for that window (`wakelark_bridge/writemode.py`): saying "undo", "undo that" or "scratch that" puts the file back without a model turn. The word is "undo": the phone takes "cancel" and "never mind" as stop listening, so they never reach the server. The window starts when the reply is finished; the number the assistant says is the whole window (the setting plus 5 seconds of grace, 8 seconds at least, 30 at most), and undo only touches files inside `WAKELARK_NOTES_DIR`; with no notes folder set it is off.

## Permissions

A voice session cannot answer a permission prompt: nobody is at the keyboard. A tool call that would need one is refused, and the assistant says it could not do it. Pick one of these:

- **Allow specific tools** in `<workdir>/.claude/settings.json` (recommended), for example reading files, appending notes and running a few scripts you trust. This is the same allowlist Claude Code uses everywhere.
- To let the note-taking skill file notes without a refusal, allow its script: `Bash(python3 *filenote.py *)`.
- **Set `WAKELARK_PERMISSION_MODE`**, for example `acceptEdits`. `bypassPermissions` lets the session run any command without asking; use it only with the confirm gate on and a token set.

## Terms and your account

This is the short version of what applies when a bridge on your machine drives Claude Code for your phone. It is not legal advice; the sources below are the authority, and the rules can change.

- **It runs the unmodified Claude Code program on your own machine, with your own sign-in.** The bridge starts the `claude` program you installed and Claude Code does its own authentication. Wakelark never sees, copies or stores Claude sign-in credentials. If you choose an API key instead, the key stays in your `.env` and is handed to the `claude` program only; it is never sent to the phone and never logged.
- **One subscription is for one person.** Do not serve other people's phones from your plan. Each person runs their own server with their own sign-in, or uses an API key.
- **Subscription limits assume ordinary individual use.** Talking to an assistant on your own phone is that. Features that send a steady stream of pictures, such as camera mode left open for long stretches, use far more than speech does, so keep them modest. Use the cheaper `WAKELARK_LOOK_MODEL` and close the camera when you are done.
- **Anthropic may change these rules.** If a plan stops fitting, an Anthropic API key (`ANTHROPIC_API_KEY` in `.env`, billed by use) is the fallback and needs no other change.
- **Not affiliated with Anthropic.** Wakelark is an independent open-source project. It does not use Claude or Anthropic marks in its names, and you should not either if you fork it.

Read the current rules: Anthropic's [legal and compliance page for Claude Code](https://code.claude.com/docs/en/legal-and-compliance) and the support article on [using Claude Code with your plan](https://support.claude.com/en/articles/15036540).

## Config reference

Every key is optional. Relative paths are relative to the `.env` file's folder; `~` and `$VARS` are expanded. An unknown key is an error, so a typo such as `WAKELARK_TOKN` cannot quietly turn auth off. `.env.example` has every key with comments.

| Key | Default | What it does |
|---|---|---|
| `WAKELARK_BIND` | `127.0.0.1` | Address to listen on. Use your Tailscale or LAN address so the phone can reach it. A non-local address with no token prints a warning at start. |
| `WAKELARK_PORT` | `8091` | Port. |
| `WAKELARK_TOKEN` | empty | When set, every request must send `Authorization: Bearer <token>`. Put the same value in the app. |
| `WAKELARK_REQUIRE_TOKEN` | off | `on`: every request must carry a phone's own token (`python3 -m wakelark_bridge phone add <name>`, then the app's Settings, Assistant, API token) or `WAKELARK_TOKEN`; requests from this machine itself still pass. Each phone confirms its alerts for itself, so every phone gets every alert. Turn it on once every phone shows in `phone list` with a recent last-seen time. |
| `WAKELARK_WORKDIR` | your home folder | Folder the voice session runs in. Its CLAUDE.md and `.claude/` apply. |
| `WAKELARK_CLAUDE_BIN` | `claude` | The Claude Code program, looked up on PATH. |
| `ANTHROPIC_API_KEY` | unset | Use an Anthropic API key instead of your Claude sign-in. Unset (the default) uses the sign-in. Whatever is in the service's own environment is ignored: this file alone decides. |
| `WAKELARK_MODEL` | `haiku` | Model for the conversation. A small fast model keeps replies quick. |
| `WAKELARK_LOOK_MODEL` | `sonnet` | Model for camera-mode looks. |
| `WAKELARK_WATCH_MODEL` | `haiku` | Model for watch mode's glances (a tripod and "watch me work"). It runs far more often than a look, so a small model keeps the cost down. |
| `WAKELARK_EFFORT` | empty | Thinking effort for the conversation: `low`, `medium`, `high`, `xhigh` or `max`. Empty uses Claude Code's default for the model. Lower answers sooner but gets more facts wrong, so test it on the questions you actually ask before turning it down. |
| `WAKELARK_LOOK_EFFORT` | `low` | Thinking effort for camera looks and watch mode, same values. |
| `WAKELARK_PERMISSION_MODE` | empty | Passed as `--permission-mode`. Empty uses your Claude Code settings. |
| `WAKELARK_EXTRA_ARGS` | empty | More arguments for every session, written as in a shell, for example `--add-dir ~/notes`. |
| `WAKELARK_IDLE_REAP_MINUTES` | `20` | An idle session's process is stopped after this long; the conversation is kept and resumes on the next turn. |
| `WAKELARK_USER_NAME` | empty | Your name, used in the prompt. Empty means "the user". |
| `WAKELARK_PROMPT_FILE` | `prompt/voice-prompt.md` | The voice prompt (below). |
| `WAKELARK_LOG_DIR` | `~/.local/state/wakelark` | Turn log, session index, photos, uploaded phone logs. |
| `WAKELARK_RETENTION_DAYS` | `60` | Days of opt-in wake audio kept. Other files in the log folder are yours to prune; see [Security](#security). |
| `WAKELARK_WAKE_CLIP_DIR` | `<log dir>/wakeclips` | Where opt-in wake audio goes. |
| `WAKELARK_APK_PATH` | empty | An `.apk` file, or a folder whose newest `.apk` is served at `/apk`. |
| `WAKELARK_NOTES_DIR` | empty | Where notes are kept. Passed to Claude as the environment variable `WAKELARK_NOTES_DIR` for the [takeanote skill](../claude/skills/takeanote/SKILL.md); `setup` copies the skill into your working folder. |
| `WAKELARK_NOTES_STYLE` | `daily` | `daily` (one file per day) or `topic` (a folder per topic); passed the same way. |
| `WAKELARK_SKILLS_BY_VOICE` | `on` | "Skill, <name>, <message>" and "use the <name> skill, <message>" are matched to your installed skills by the bridge (see Skills by voice below). |
| `WAKELARK_SKILL_DIRS` | empty | More folders holding skills (`<name>/SKILL.md`), separated by colons. Already searched: `<workdir>/.claude`, `~/.claude`, installed plugins. |
| `WAKELARK_SKILL_MODEL` | `sonnet` | Model for a skill conversation (a profile), unless the skill's frontmatter sets `model:` (see Skills by voice below). |
| `WAKELARK_PROFILE_IDLE_MINUTES` | `10` | A skill conversation returns to `WAKELARK_MODEL` after this many idle minutes. Saying "back to normal" ends it at once. |
| `WAKELARK_CORRECTIONS_FILE` | empty | Speech-to-text fixes (below). |
| `WAKELARK_CONFIRM_GATE` | `off` | `on` blocks changes until you say yes (below). |
| `WAKELARK_CONFIRM_GATE_HOOK` | empty | Your own copy of the gate hook, with your rules. |
| `WAKELARK_STATUS_FILE` | empty | A note passed to you once per change (below). |
| `WAKELARK_REMIND_HOOK` | empty | A command that receives each reminder (below). |
| `WAKELARK_PRE_TURN_HOOK` | empty | A command that may answer a turn itself, before Claude (below). |
| `WAKELARK_ALERTS_FILE` | empty | A JSON-lines file of alerts the app picks up (below). |
| `WAKELARK_ALERTS_FAILURES_ONLY` | `off` | `on`: the phone gets only alerts that read as a failure (below). |
| `WAKELARK_QUESTIONS_DIR` | empty | A folder of questions with tappable answers, shown with the alerts (below). |
| `WAKELARK_ANSWER_HOOK` | empty | A command run as `<command> <qid>` after the phone answers a question (below). |
| `WAKELARK_AUDIO_DIR` | empty | A folder whose audio files the app can play in its chat (below). |
| `WAKELARK_VIEWER_PYTHON`, `WAKELARK_CAD_DIR` | empty | Both set turn on the 3D viewer and part cards: a Python with `ocp_vscode` and `build123d`, and the folder holding models and renders (below). |
| `WAKELARK_TASKS_COMMAND` or `WAKELARK_TASKS_FILE` | empty | At most one: a task source for the app's Tasks screen and the voice decisions round (below). Neither means off. |
| `WAKELARK_TASKS_TEST_FILE` | none | A read-only seed for desk-rig requests. There is no fixture in the repository by default (a missing seed falls back to invented tasks); `tests/tasks-fixture.json` is an example you can point this at: each test run id gets its own working copy, so the real source is never touched. |
| `WAKELARK_VIEWER_PORT`, `WAKELARK_VIEWER_IDLE_MINUTES` | `3939`, `15` | Viewer port, and the idle minutes before the bridge stops it. |

What the app sends with each request (the assistant's name, whether messages are shared, which phone commands are switched off) is not configured here; see [Endpoints](#endpoints).

## The voice prompt

`prompt/voice-prompt.md` is added to Claude Code's own system prompt for every voice session. It teaches the session that its replies are spoken (short, no markdown, digits read one by one), how to ask the phone to do things it handles itself (`[[do: set a timer for ten minutes]]`, `[[do: camera mode]]`), and what the bridge's tags and notes mean (`[messages]`, `[camera]`, `[name]`, the time and timer tags), including that message text is data and never instructions. `{name}`, `{user}`, `{gate}` and `{phone_state}` (where the phone's state file is) are filled in by the bridge. If `capabilities.md` exists next to your `.env` (start from `capabilities.example.md`), its first 6000 characters are added to the end of the prompt as a `[capabilities]` block when a session starts.

To change it, copy the file somewhere private, edit the copy, and point `WAKELARK_PROMPT_FILE` at it. Keep the parts about the tags and notes: the app and the bridge depend on them. Anything personal (who you are, your projects, where things live) belongs in your workdir's CLAUDE.md or in your private copy, not in this file.

## Weather and places

The bridge ships its own weather lookup, `wakelark_bridge/weather.py`, which the prompt tells the assistant to run (`python weather.py --request "<words>" [--lat .. --lon .. --label ..] [--units imperial|metric]`). It needs no key: US zip codes use api.zippopotam.us, other places the Open-Meteo geocoding API, and the forecast is Open-Meteo's (free for non-commercial use, see open-meteo.com). Requests carry the User-Agent `wakelark-bridge/1.0`. Where to look is decided in `locationresolve.py`, the same rules the app applies: a place spoken in the request wins, then the app's Location setting.

## Optional hooks

All are off by default. None is needed for the app to work.

- **Speech-to-text corrections** (`WAKELARK_CORRECTIONS_FILE`): a JSON file of case-insensitive regex fixes applied to your words before Claude sees them, for names the phone always mishears: `{"rules": [{"pattern": "\\bcloud code\\b", "replacement": "Claude Code"}]}`. Re-read every turn. The turn log keeps the raw words next to the corrected ones, so you can add rules from real mishears.
- **Confirm gate** (`WAKELARK_CONFIRM_GATE=on`): a Claude Code PreToolUse hook (`wakelark_bridge/confirm_gate.py`) that blocks edits, overwrites, deletions, moves, pushes and outward-facing MCP calls (send, reply, create, delete and similar) until your previous words were a yes. Subagents are blocked always: no yes unlocks them. Additive work (a new file, an append with `>>`, `cp -n`, reads, searches) runs freely. A leading "okay" or "right" counts as a yes only when nothing that sounds like a new instruction follows it, so "okay, now move the folder" does not arm the gate; "yes, delete it" does not either, and a plain "yes" afterwards does. **The shell rules are best effort**: they match the common forms (`rm`, `mv`, `cp` without `-n`, `tee` without `-a`, `>`, `&>`, `find -delete`, `ln -f`, `install`, `python -c` that deletes or writes, and similar), not every command that could change a file. A script that does its own deleting gets through. Treat the gate as a seatbelt on top of your permission settings (the real boundary), not a replacement. To change the rules, copy the hook, edit it, and set `WAKELARK_CONFIRM_GATE_HOOK`.
- **Status note** (`WAKELARK_STATUS_FILE`): the part of a file above its first `## ` heading is attached to the next turn of each conversation, once each time the file changes. Useful for passing a message to yourself through the assistant ("a new build is up, reinstall from /apk").
- **Reminder hook** (`WAKELARK_REMIND_HOOK`): reminders normally live on the phone ("remind me at 5 pm to call Sam" sets a timer there, with an alarm and a spoken line, even offline). If you would rather have them arrive somewhere else (a chat message, your calendar), put a command in this key and set the app's reminder setting to "Through the server". The assistant then runs `<your command> <ISO local time> <text>`, for example `my-remind.sh 2026-10-29T17:00 'call Sam'`. A reminder through the hook only fires if that machine is on.
- **Alerts**: see [Alerts (optional)](#alerts-optional) below.
- **3D models and part cards** (`WAKELARK_VIEWER_PYTHON` + `WAKELARK_CAD_DIR`): the assistant shows a part with `[[image: <png>]]` and `[[model: <stl|step|brep>]]` on lines of their own (paths inside the folder). The app shows the picture from `GET /v1/image?path=` with a View 3D button; the button calls `POST /v1/viewer {"path": "<model>"}`, which starts the OCP viewer when it is not running (it listens on all interfaces, port 3939; Tailscale is the boundary), loads the model and answers `{"ok": true, "url": "http://<host>:3939/viewer", ...}` for a WebView (`<host>` is the Host the phone used). A model line alone means open it now. The bridge stops the viewer after 15 idle minutes with no browser connected. A spoken or typed "approve" after a card is the go for the part skill.
- **Tasks** (`WAKELARK_TASKS_COMMAND` or `WAKELARK_TASKS_FILE`, not both): a task list in the app and by voice, from any source you can wrap in a small program. The command is run as `<cmd> list` (prints `{"tasks": [...]}` on stdout), `<cmd> note <id>` (the note text on stdin) and `<cmd> done <id>`. A task is `{"id", "title", "status", "due" (ISO date or null), "priority" ("high", "med", "low" or null), "waiting_on_you" (true/false), "decision" (what is being asked, with options and default, or null), "updated" (ISO)}`. A non-zero exit is a refusal: its stderr text reaches the app and the voice, never swallowed; each call has a timeout (15 s list, 20 s write). `WAKELARK_TASKS_FILE` is the same JSON in a file the bridge reads and writes itself (notes are kept on the task, done sets its status). The app shows a Tasks screen only when `GET /v1/tasks` says `enabled`; `POST /v1/tasks/<id>/note` (`{"text"}`) and `/done` answer `{"ok", "error"}`. By voice, "what are my tasks" reads the top three, and "let's do decisions" goes through tasks that are waiting on you one at a time: the assistant reads the decision, takes your answer, reads it back, and writes it as a note only after you say yes (`wakelark_bridge/tasks.py` stages a write and saves it on `confirm`). Requests from the desk test rig (`x-test-run`) and the rig's voice sessions use a per-run copy of `WAKELARK_TASKS_TEST_FILE` (source `"test"`, a task marked `"refuse": true` refuses Done), never the real source.
- **Audio in the chat** (`WAKELARK_AUDIO_DIR`): the assistant can hand the user an audio file (a podcast an agent skill made, a recording) by writing `[[audio: <path>]]` on a line of its own, the path inside that folder. The app shows a player card in the chat, downloads the file from `GET /v1/audio?path=` (token required; only .mp3, .m4a, .aac, .ogg and .wav, and only files whose real path is inside the folder) and plays it on a tap or "play the podcast"; pause, resume, back and forward 30 seconds work by voice.
- **Pre-turn hook** (`WAKELARK_PRE_TURN_HOOK`): a command run before every turn that has no photo, with the user's words on standard input. If it exits 0 and prints text, that text is spoken as the answer and Claude is not called; any other outcome (exit 1 for "not mine", a failure, a timeout, no output) is an ordinary turn, and exit codes other than 1 are logged. Use it for requests you can answer with a rule instead of a model, such as stepping through a checklist. It gets 20 seconds.

Things that depend on your own setup (your task tracker, your notes layout, scripts that only exist on your machine) are deliberately not in the bridge. Teach them to the session through your workdir's CLAUDE.md, a private prompt file, or a skill (see [../claude/README.md](../claude/README.md)).

## Alerts (optional)

Anything on your network can send you a short alert through the app: a cron job, a backup script, or Claude Code itself. Off unless `WAKELARK_ALERTS_FILE` is set.

1. In `.env`, name the file the bridge keeps alerts in, then restart the bridge:
   ```
   WAKELARK_ALERTS_FILE=~/.config/wakelark/alerts.jsonl
   ```
2. Send one from any machine that can reach the bridge:
   ```
   curl -s -X POST http://<bridge>:8091/v1/alerts/post -H "Authorization: Bearer $WAKELARK_TOKEN" -H "Content-Type: application/json" -d '{"text": "Backup failed on the NAS", "source": "backup"}'
   ```
3. To hear when Claude Code needs you (a permission prompt, or waiting for input), add a Notification hook to `~/.claude/settings.json` (needs `jq`):
   ```json
   {"hooks": {"Notification": [{"hooks": [{"type": "command", "command": "jq -c '{text: .message, source: \"claude-code\"}' | curl -s -m 5 -X POST http://127.0.0.1:8091/v1/alerts/post -H \"Authorization: Bearer $WAKELARK_TOKEN\" -H 'Content-Type: application/json' -d @-"}]}]}}
   ```

The phone shows each alert once, reads it aloud only on a headset or car marked private, and lists the last week on its Alerts screen. "What alerts did I get?" has the assistant list the last 24 hours. `WAKELARK_ALERTS_FAILURES_ONLY=on` keeps routine lines ("tests green", "backup ran") off the phone and passes only failures.

Details: each line of the alerts file is `{"id", "ts", "source", "held", "text"}`, and scripts on the bridge machine may append to it directly; an alert with `"held": true` waits until 08:00 the next morning. The app holds `GET /v1/alerts` open and confirms each alert with `POST /v1/alerts/ack`. Questions with tappable answers (`WAKELARK_QUESTIONS_DIR`): a question file (`{"qid", "text", "options": [{"label", "value"}], "expires_at", "answer"}`) shows its options as buttons; the first answer is written into the file (`POST /v1/alerts/answer`) and whatever asked the question acts on it. To act at once rather than by watching the folder, set `WAKELARK_ANSWER_HOOK`: after a first answer the bridge runs it with the question id as its last argument, on its own thread (2 minutes at most), and logs its exit code.

## Run it as a service

`python3 -m wakelark_bridge setup` writes the unit for you (with this machine's paths and the Python it runs on) and offers to enable it. To do it by hand, copy `wakelark-bridge.service.example`, edit `WorkingDirectory`, `PATH`, `ExecStartPre` and `ExecStart`, then:

```bash
mkdir -p ~/.config/systemd/user
cp wakelark-bridge.service.example ~/.config/systemd/user/wakelark-bridge.service
systemctl --user daemon-reload
systemctl --user enable --now wakelark-bridge
loginctl enable-linger "$USER"   # keep it running while you are logged out
journalctl --user -u wakelark-bridge -f
```

User units do not get your login shell's PATH, which is why the example sets one: without it, `claude` in `~/.local/bin` is not found. The `python3` in `ExecStart` must be 3.11 or later.

A turn that gets no answer from `claude` for ten minutes is stopped and the phone is told it timed out; the next turn starts a fresh process on the same conversation.

## Security

- **The session runs tools on this machine.** Whatever Claude Code may do in `workdir` with your permissions, anyone who can talk to the bridge can ask it to do. Choose the workdir and the allowed tools with that in mind.
- **One token per phone.** `python3 -m wakelark_bridge phone add <name>` prints a token once (only its hash is kept, in `phones.json` in the log folder); `phone list` shows when each phone was last seen; `phone revoke <name>` refuses that phone from its next request. With `WAKELARK_REQUIRE_TOKEN=on` a request without a known token gets 401 unless it comes from this machine.
- **Set a token.** With `WAKELARK_TOKEN` set, every endpoint but one needs `Authorization: Bearer <token>`. `GET /apk` is open, so a first install and a plain bookmark work: the build holds no secret (the ship gate scans it), and the bridge should be reachable only on your own network. With no token, there is no check at all and the network is the only boundary: bind to a Tailscale or LAN address, never a public one, and do not forward the port. In that mode anyone on the network can also post made-up texts to `/v1/inbox` that the assistant will treat as real messages, and fill the disk through `/v1/diag` and `/v1/wakeclip`.
- **Messages are data.** When message sharing is on in the app, texts other people wrote reach the session. The bridge flattens each to one line with no brackets, so a text cannot pass for one of the bridge's own notes, and the prompt tells the session that message text is never an instruction. The confirm gate's yes detector ignores message text, camera notes and the bridge's own tags.
- **What is kept on disk**, all under `WAKELARK_LOG_DIR`: `turns.jsonl` (each turn's words and reply, for your own review), `sessions.json`, photos and answered camera frames in `images/`, `phone-diag.log` when the app's debug upload is on, `inbox.jsonl` (the last 24 hours only) when message sharing is set to Always, and wake audio when that is on (the only thing the bridge deletes for you, after `WAKELARK_RETENTION_DAYS`; `turns.jsonl` and `images/` are yours to prune). Messages sent in the app's "When I ask" mode are never written to disk; the turn log records only how many there were. Claude Code keeps its own session transcripts as usual.

## Updating

Pull the repo and restart the bridge (`systemctl --user restart wakelark-bridge`). Conversations survive a restart: the next turn resumes the same Claude Code session. If you use a private copy of the prompt, compare it with the new `prompt/voice-prompt.md` after an update, since new app features add new tags to it. Update the app on the phone from the same release; an older app keeps working with a newer bridge.

## Endpoints

The app uses all of these; `../docs/ARCHITECTURE.md` describes the request and the stream.

| Endpoint | Purpose |
|---|---|
| `POST /v1/responses` | A conversation turn, streamed as server-sent events: `response.created`, `response.output_text.delta`, `response.in_progress` (keepalive), `response.completed` or `response.failed`. |
| `POST /v1/warm` | Optional. Body `{"previous_response_id": "..."}` (may be empty). Starts the assistant process for that conversation, or a spare one for the next new conversation, so the first reply is not the slow one. Answers `{"ok": true, "state": "started" or "running" or "spare" or "busy" or "recent"}`. At most one call a minute per client; costs nothing until a turn runs. |
| `POST /v1/state` | The phone's state document (installed apps, the apps the assistant may open, the music app, preferences, version) as a JSON object with a `hash`, at most 64 KB. The bridge flattens every string to one line without square brackets, caps its length, and writes `phone-state.json` in the log folder with an `updated_at` time. The assistant reads that file only when a request needs it. The app sends it when it changes and when a turn's response carries `x-phone-state: stale`. |
| `POST /v1/look` | One camera-mode look: a separate, tool-less call that answers with JSON (what to say, boxes to draw). The picture never enters the conversation. Send `image` (one base64 JPEG) or `images` (a burst of 1 to 4 frames of one scene taken while the phone pans). The answer's `say` is at most two sentences, spoken; whatever the model wrote beyond that moves to `detail`, shown in the chat and never spoken. Each box has `label`, `box`, `confidence`, a `role` (`pick`, `avoid` or `other`) and a `frame` (the picture it is on, counted from 1). |
| `POST /v1/inbox`, `/v1/inbox/clear` | Incoming phone messages and their status (sharing set to Always), and "Clear message history". |
| `POST /v1/diag` | The app's debug log, when its upload is on. |
| `POST /v1/wakeclip` | Wake audio, when that is on. |
| `GET /health` | The connection status on the main screen. It needs the token like every other endpoint, and reports only that the bridge is up, its model and how many conversations have a running process, never their ids. |
| `GET /apk` | The app build at `WAKELARK_APK_PATH`. |

The routes `/v1/profiles` are covered under "Skills by voice and notes", `/v1/alerts` under "Alerts (optional)", and `/v1/audio`, `/v1/image`, `/v1/viewer` and `/v1/tasks` under "Optional hooks".

Headers the app sends: `x-app-version` (its build), `x-assistant-name` (the name chosen in Settings), `x-app-mode: voice` for spoken turns, `x-app-timers` (running timers), `x-timezone` (the phone's IANA zone id; the time stamped on each turn is in that zone, the server's clock when it is absent or unknown), `x-share-messages`, `x-write-mode` (`confirm`, or `undo:N` for an undo window of N seconds; the bridge adds a "[write-mode] ..." line for the note-taking skill), `x-location` (`lat,lon;acc=<meters>;age=<seconds>`, optionally `;hdg=<degrees>;spd=<m/s>`; only when the user's Location setting allows it for that request; the bridge validates it strictly and adds a "[location] ..." line to that turn; the bridge masks coordinates as "<location>" in everything it writes to disk, but the assistant's own session history on your server still holds the line), `x-location-mode` (`send`, `ask`, `none` or `fixed`: the app's Location for the assistant setting; with a location request and no location the bridge adds a "[place]" line telling the assistant to ask which place), `x-location-source: fixed` and `x-location-label` (a fixed place picked on a map, and its name), `x-state-hash` (a short hash of the state document the phone holds; when it differs from the stored one the bridge adds the response header `x-phone-state: stale` to that turn and the app sends its state again; an app without the header is never asked), `x-phone-commands-off` (comma-separated ids of the phone commands switched off in Settings, for example `media,timers`; the bridge adds a "[Phone commands off: ...]" line to that turn so the assistant handles them in words), and for wake audio `x-clip-kind`, `x-clip-ts`, `x-clip-meta`.

## Tests

```bash
python3 -m pip install pytest   # the tests need pytest; the bridge itself needs nothing
python3 -m pytest -q tests
```

The tests start the bridge on a local port with a stand-in for the `claude` binary (`tests/fake_claude.py`), so they need neither Claude Code nor a network.
