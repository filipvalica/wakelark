# FAQ

## Does it work without a server?

Only in part. The guided setup needs a server address to finish, and anything that needs an answer from the assistant needs your own server running the bridge in `server/`. With the server down, the phone still handles timers, the stopwatch, alarms, volume, the flashlight, media controls, photos, calls and the text-message flow. There is no hosted service.

## What does it cost?

The app and the bridge are free (Apache-2.0). You pay for your own Claude access: either your Claude subscription or an Anthropic API key billed by use. The bridge defaults to a small, fast model for conversation (`WAKELARK_MODEL=haiku`), a larger one for camera looks (`WAKELARK_LOOK_MODEL=sonnet`) and a small one for watch mode (`WAKELARK_WATCH_MODEL=haiku`). Camera mode sends pictures, so it uses far more than speech does. Keep it modest, and read the account notes in [server/README.md](server/README.md#terms-and-your-account). One subscription is for one person. Do not serve other people's phones from your plan.

## What data goes where?

- **Your voice:** turned into text on the phone by the phone's own speech recognition. Audio is not sent to your server or to the author.
- **Your words, replies and photos you attach:** phone to your server, then to Claude through your Claude Code. The author never sees them.
- **Text messages:** by default, message content stays on the phone. Settings, Privacy, can share messages "when I ask" or "always". With "always", they are uploaded to your server and kept 24 hours.
- **Phone state:** the app sends your server a small state document (version, preferences, names of installed apps with a launcher icon, which apps the assistant may open). Settings that look like secrets are stripped by both sides. By default it also tells the assistant what the phone did (command name, first words you said, time), which alarms and timers are set, and which settings are on. Settings, Privacy, has a switch for each. Messages and contacts are off by default.
- **Location:** one setting, "Location for the assistant", with four choices: send when needed, ask first, no access, or a fixed place. If you allow it, your position goes to your server with the requests that need a place. "Remember where I parked" keeps one spot on the phone only.
- **Debug log and wake audio:** both off by default, both sent to your server only if you turn them on.
- **The author's servers:** there are none. The app's dependency list (`app/build.gradle.kts`) has no analytics or ad libraries. You can check the source.

Your server keeps a turn log, photos and session data under `WAKELARK_LOG_DIR` (default `~/.local/state/wakelark`). Those files are yours to prune. Claude Code keeps its own session transcripts as usual.

Outside lookups: the bridge's weather helper calls Open-Meteo and zippopotam.us. The place picker loads OpenStreetMap tiles and the Open-Meteo geocoder from the phone.

## The app says it cannot reach my server

Work from the outside in.

1. Is the bridge running? `systemctl --user status wakelark-bridge`, or look at the terminal where you started it.
2. From the `server/` folder, does `python3 -m wakelark_bridge --check` pass?
3. Can the phone reach the address at all? Open `http://<address>:8091/health` in the phone's browser. With a token set it answers `unauthorized`, which still proves the path works. No answer means a network problem: Tailscale off on the phone, the phone on a different Wi-Fi, or the bridge bound to `127.0.0.1` (only the computer itself can reach that; set `WAKELARK_BIND` to the Tailscale or LAN address).
4. In the app, Settings, Assistant & server, tap the test button. It names the failure: name not found, nothing listening on that port, no answer, too slow, a failed secure connection, the token refused, or something that is not the bridge.
5. "A failed secure connection" on a plain-HTTP server: type `http://` in front of the address.
6. "The server refused the token": the token in the app must match `WAKELARK_TOKEN` in `.env`, or a token from `phone add`. If you revoked the phone's token, add a new one.

## Can I use more than one phone?

Yes. From the `server/` folder, make a token for each with `python3 -m wakelark_bridge phone add <name>`, and enter it in that phone's Settings, Assistant & server. Each phone then confirms alerts for itself, so every phone gets every alert. One Claude subscription is still for one person.

## Why did it stop listening?

Two common causes.

- **The sleep timer.** Voice mode turns itself off, without a sound, after a set time with no wake. The default is 1 hour, and you can set 15 minutes to 24 hours in Settings, Conversation, Advanced. Tap Armed to turn it back on.
- **Battery saving.** Android can stop the listener without telling you. Allow background use under Settings, Permissions & access.

## What can I say?

Ask "what can you do?" or open Help from the menu. Settings, Phone commands & camera, lists every phone command with example phrases and an on/off switch.

## Why isn't it on Google Play?

It has not been submitted to Play. For now it is built from source. See [INSTALL.md](INSTALL.md).

## Which phones work?

Android 8.0 or newer, 64-bit ARM (arm64-v8a), with Google speech recognition and Android text-to-speech. The author tests on two phones and an emulator. Other phones, and some makers' battery managers and speech services, may behave in other ways. A bug report with your phone model and Android version helps.

## How does the wake word behave?

The default wake phrase is "Hey Isaac". You can rename the assistant in Settings, Assistant & server, and the phrase follows ("Hey <name>"). The on-device listener spots only "Hey" plus the assistant's name. Any other phrase falls back to Google speech recognition, which works but pauses other audio each time it re-arms. Wake listening runs on the phone and takes no audio focus, so music keeps playing. A new name starts out less reliable than the default, and a name that sounds like everyday words can wake by accident. Wake detection is not perfect: Settings, Wake word, has a wake test, a calibration step and a sensitivity slider. An optional "save wake audio for tuning" switch under Privacy sends clips to your own server.

## What about battery?

The app listens all day when voice mode is on, so it uses some battery. I have not measured it, so there is no figure here. Android's battery saving can stop the listener, which is why the app asks to be exempt. The sleep timer turns voice mode off after a quiet hour by default. Turn voice mode off when you do not need it.

## Why does Android warn about the accessibility service?

The service exists for one thing: taking a screenshot when you ask by voice. It declares only that capability. It reads no screen content, receives no events and sends nothing by itself. It is optional, and the rest of the app works without it. Android asks you to switch it on yourself, and on newer versions an app installed outside the Play Store may need "Allow restricted settings" first.

## Is it affiliated with Anthropic?

No. It is an independent project. It is not made, endorsed or supported by Anthropic. "Claude" and "Claude Code" are Anthropic's names. Wakelark runs the unmodified `claude` program on your machine with your own sign-in. If you use your Claude sign-in, the bridge never sees or stores your credentials. If you choose the API-key option, setup writes your `ANTHROPIC_API_KEY` to `server/.env` on your machine, so keep that file private.

## Can I use it with something other than Claude Code?

The app needs one streaming endpoint, `POST /v1/responses`, described in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Any backend that speaks it works. Only the bridge in `server/` is tested.

## Is it safe to expose the server to the internet?

No. The session runs tools on your machine. Use Tailscale or your home network, set a token (a fresh server does not require one: see [SECURITY.md](SECURITY.md)), and read the Security section of [server/README.md](server/README.md#security).

## How do I report a bug?

Open an issue and fill in the form. A useful report says what you said or did, what you expected, what happened, your phone and Android version, and the app version (Settings, About). See [CONTRIBUTING.md](CONTRIBUTING.md). For security problems use [SECURITY.md](SECURITY.md) instead.
