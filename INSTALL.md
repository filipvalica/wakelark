# Install

This guide takes you from nothing to a phone that answers. There are two halves: a server you run on your own computer, then the app on the phone. Do the server first. The app's guided setup needs its address.

Contents: [Before you start](#before-you-start) | [Part 1: the server](#part-1-the-server) | [Part 2: the phone](#part-2-the-phone) | [Build the APK from source](#build-the-apk-from-source) | [Updating](#updating)

## Before you start

You need:

- A Linux or macOS computer that stays on while you use the phone. The automatic service install is for Linux with systemd; on macOS you start the bridge yourself.
- Python 3.11 or newer on that computer. The bridge has no packages to install.
- Claude Code installed there, with `claude` working in a terminal. Either sign in with your own Claude account (run `claude` once and follow the prompts), or have an Anthropic API key.
- An Android 8.0 (API 26) or newer phone with an arm64 processor, with Google speech recognition and Android text-to-speech (standard on most phones).
- A way for the phone to reach the computer: [Tailscale](https://tailscale.com) on both, or the same home Wi-Fi.
- To build the app: JDK 17 and the Android SDK on any computer ([build from source](#build-the-apk-from-source)). The first release is source only: there is no APK to download.

## Part 1: the server

The bridge is a small Python program in `server/`. It takes text from the phone and runs it as a turn in a Claude Code session in a folder you choose. Full reference, with every setting: [server/README.md](server/README.md).

### 1. Get the code

```bash
git clone https://github.com/filipvalica/wakelark.git
cd wakelark/server
```

### 2. Run setup

```bash
python3 -m wakelark_bridge setup
```

Setup checks that Python and Claude Code are fine, then asks a few questions. Press Enter to take the suggested answer.

- **How Claude signs in.** It uses your own sign-in. If Claude is not signed in on this machine, it offers an API key instead (typing is hidden).
- **Address to listen on.** The default is your Tailscale address when Tailscale is installed, otherwise `127.0.0.1`, which only this computer can reach. For a phone, use your Tailscale or LAN address.
- **Port.** The default is 8091.
- **Access token.** Enter for a new random one ('none' for no token, which is not advised). It is shared by every phone. Per-phone tokens come in step 5.
- **Folder Claude works in.** The session runs there with that folder's CLAUDE.md, skills and settings. The default is your home folder. Pick a smaller folder if you can.
- **Your name**, so the assistant can address you (optional).
- **Notes folder** (optional). If you set one, setup offers to copy the note-taking skill into your working folder.
- **Spoken yes before changes.** If you answer yes, the confirm gate blocks edits, deletions and similar changes until your previous words were a yes.
- **Service.** On Linux it offers to install a systemd user unit and start it.

Setup writes `.env` (readable only by you) in the `server/` folder and ends by printing the address and token to enter in the app. Keep that output open for Part 2.

Prefer to edit by hand? Copy `.env.example` to `.env`. The two settings that matter first are `WAKELARK_BIND` and `WAKELARK_TOKEN`. An unknown key in `.env` is an error on purpose, so a typo cannot turn the token off without a warning.

### 3. Allow the tools the voice session may use

A voice session cannot answer a permission prompt, because nobody is at the keyboard. A tool call that needs one is refused, and the assistant says it could not do it. Allow the tools you want in `<working folder>/.claude/settings.json`, the same allowlist Claude Code uses everywhere, or set `WAKELARK_PERMISSION_MODE` in `.env`. `bypassPermissions` lets the session run any command without asking, so use it only with the confirm gate on and a token set. Details: [server/README.md, Permissions](server/README.md#permissions).

### 4. Check and start

```bash
python3 -m wakelark_bridge --check
```

This validates `.env` and prints a line starting `config ok`. Start the bridge:

- With the service: `systemctl --user enable --now wakelark-bridge`, then `loginctl enable-linger "$USER"` so it keeps running when you are logged out. Logs: `journalctl --user -u wakelark-bridge -f`.
- Without it: `python3 -m wakelark_bridge`, in a terminal you leave open.

### 5. Give each phone its own token (recommended)

The shared token works, but a token for each phone lets you refuse one phone without changing the others, and lets every phone receive every alert.

```bash
python3 -m wakelark_bridge phone add my-phone
```

It prints the token once. Only a hash is kept on the server. Enter that token in the app instead of the shared one (Part 2). Other commands:

```bash
python3 -m wakelark_bridge phone list            # created and last-seen times
python3 -m wakelark_bridge phone revoke my-phone # refuse that phone from its next request. Only enforced when WAKELARK_TOKEN or WAKELARK_REQUIRE_TOKEN=on is set.
```

Once every phone shows a recent last-seen time in `phone list`, you can set `WAKELARK_REQUIRE_TOKEN=on` in `.env` and restart the bridge. Then every request must carry a phone's own token or the shared one. Requests from the computer itself still pass.

**Why this matters.** `WAKELARK_REQUIRE_TOKEN` is off on a fresh server. With it off and no `WAKELARK_TOKEN` set (setup's 'none', or a hand-made `.env`), a bridge the phone can reach accepts any request from anyone who can reach it, and runs it in a Claude Code session that can use tools. With `WAKELARK_REQUIRE_TOKEN=on`, requests from the server's own machine skip the token. `GET /apk` is served without a token in every case. The fix is one line in `.env`, after you have made a token for each phone: `WAKELARK_REQUIRE_TOKEN=on`. See [SECURITY.md](SECURITY.md).

### 6. Make the server reachable from the phone

The bridge listens on `WAKELARK_BIND` and `WAKELARK_PORT` (default port 8091). The phone needs an address it can reach.

- **Tailscale (recommended).** Install Tailscale on the computer and the phone and sign in to the same tailnet. Bind the bridge to the computer's Tailscale address (`tailscale ip -4`), or let setup pick it. In the app, enter the Tailscale address or machine name, for example `server.example.ts.net:8091`. Nothing is opened to the internet, and Tailscale encrypts the traffic.
- **Home Wi-Fi.** Bind to the computer's LAN address and enter it with the port, for example `192.168.1.20:8091`. It works only while the phone is on that network.
- **Never** bind to a public address or forward the port. Anyone who reaches the bridge can ask your Claude Code to run tools on that machine.

Check the path before you go to the phone. Open `http://<address>:8091/health` in the phone's browser. With a token set it answers `unauthorized`, which still proves the phone can reach the server.

The bridge speaks plain HTTP and has no TLS of its own. The app assumes `http://` for loopback, private LAN and Tailscale addresses (including `.ts.net` names) and `https://` for anything else, unless you type the scheme yourself. Over Tailscale that is fine. On a LAN, the token and your words cross your Wi-Fi unencrypted. If you want HTTPS, put a reverse proxy you trust in front of the bridge; the repository does not ship one.

## Part 2: the phone

### 1. Get the APK onto the phone

The first release is source only, so build the APK yourself: [build from source](#build-the-apk-from-source). Then either:

- copy `wakelark.apk` to the phone (cable, cloud drive, any way you like) and open it there, or
- from the computer with a USB cable and USB debugging on: `adb install wakelark.apk`, or
- serve it from your bridge: set `WAKELARK_APK_PATH` in `.env` to the APK (or a folder whose newest `.apk` is used), restart the bridge, and open `http://<address>:8091/apk` in the phone's browser. `/apk` is served without a token, so a first install and a bookmark work. Anyone who can reach the bridge can download that file, so keep the bridge off the public internet.

Android asks you to allow installs from the source you opened the file with (your browser or file manager). Allow it for this install. You can turn it off again afterwards.

### 2. Guided setup

The first time the app opens with no server address saved, it starts a guided setup of eight steps. Each page says in one line why it asks. Back and Next move between pages. Only the server and the microphone cannot be skipped. Everything can be changed later in Settings, and "Run setup again" is on the Permissions & access page.

1. **Welcome.** A reminder that you need your own server.
2. **Your server (required).** Type the server address (`server.example.ts.net:8091`) and the token (the shared one from setup, or the one from `phone add`). Tap **Test connection**. It says what went wrong in plain words: name not found, nothing listening on that port, no answer from the address, the token refused, or something answering that is not the Wakelark bridge. If a plain-HTTP server fails with a secure-connection error, type `http://` in front of the address. You can go on without a passed test, but the app asks first.
3. **Microphone (required).** Tap **Allow the microphone**.
4. **Notifications and background use.** Allow notifications (Android 13 and newer) so you can see when it is listening and stop timers. Allow background use so battery saving does not stop the wake listener. The page also offers an optional switch to let alerts through Do Not Disturb.
5. **Texts (optional).** Two buttons: **Read and reply to messages** opens Android's notification access page, where you find the app in the list and turn it on; **Send new texts** asks for SMS permission. A choice follows for whether the assistant may see your messages: off, when you ask, or always. The default is off, and then message content never leaves the phone.
6. **Voice button (optional).** Opens Android's assistant settings. Choose the app as the digital assistant so an earbud, headset or car voice button can start it, also with the screen locked.
7. **Name and wake test.** Choose the assistant's name (the wake phrase is "Hey" plus the name; "Isaac" by default). Start the test and say the phrase a few times, pausing between tries. It counts what it heard.
8. **All set.** A list of things to try. **Finish** turns on voice mode on a first install.

The camera, calls and contacts, location and calendar are not asked here. The app asks the first time a command needs one, with the reason. If you refuse twice, Android stops showing its dialog, and the app tells you where the setting is.

### 3. Permissions and special access

Settings, Permissions & access lists every permission with its state ("Allowed" or "Not allowed" and an Allow button) and a count such as "9 of 11 allowed". Nothing here sends data anywhere except your own server (and the lookups noted under Internet).

| Permission | Why |
|---|---|
| Microphone | Wake phrase and speech recognition. Wake listening runs on the phone. |
| Internet, network state | Talk to your server and check it is reachable. The place picker also loads OpenStreetMap tiles and searches the Open-Meteo geocoder. |
| Foreground service (microphone, camera, location types) | Keeps the listener running with a visible notification. |
| Notifications (Android 13 and newer) | The listening notification, timers, alarms and alerts. |
| Camera | "Take a photo", "take a look at this" and camera mode. |
| Contacts, Call phone, Answer phone calls | "Call Sam" by name, and answering a ringing call by voice. Contacts stay on the phone unless you turn on Settings, Privacy, Contacts (off by default); then only the few matches for a request go to your server. |
| Send SMS | Sending a new text by voice. Replies to chat-app messages go through the notification's Reply button instead. |
| Calendar (read only) | "What is on my calendar". |
| Location (fine and coarse) | "Remember where I parked", and the "Location for the assistant" setting (Settings, Privacy). Off by default. |
| Write secure settings (`WRITE_SECURE_SETTINGS`) | Optional. Not asked for in the app: it can only be granted over adb (`pm grant`). It lets the app restore screen access that an update switched off. |
| Exact alarms | Timers that ring on time with the screen off. Granted at install on Android 13 and newer. |
| Full screen intent | Opens the Stop and Snooze screen when an alarm rings on a locked phone. |
| Vibrate | Alarm vibration. It can be turned off in Settings, Phone commands, Alarm. |
| Run at startup | Restores timers, alarms and listening after a reboot. |
| Wake lock, modify audio settings | Keep listening with the screen off and route sound to earbuds. |
| Ignore battery optimizations | The listener runs all day. Battery saving can stop it without telling you. |
| Notification policy (Do Not Disturb access) | Lets alerts from your server come through Do Not Disturb, as a text does. Optional. |

Access you switch on yourself in Android settings (each has a row with a button that opens the right page):

- **Read and reply to messages (notification access).** Needed for the texts feature only.
- **Screen reading for screenshots (accessibility service).** Optional. It can take a screenshot when you ask by voice. It reads no screen content and sends no events. On Android 13 and newer, an app installed outside the Play Store may need "Allow restricted settings" first, under the app's page in Android settings.
- **Full screen alerts and Alarms and reminders.** Rows that open Android's own pages when the app does not have the grant.
- **Do Not Disturb access.** Optional, as above.
- **Default digital assistant app.** Optional, for the earbud or car voice button.

The manifest also lists some music and map apps, the launcher apps (so "open <app>" can find an app to start), the speech and text-to-speech services, and the project's earlier app (to tell you if it is still installed), so Android lets the app find them. It does not request broad access to your installed apps.

### 4. First test

1. On the main screen, check the line under the title. It should read **Server connected**. If it does not, see the [FAQ](FAQ.md#the-app-says-it-cannot-reach-my-server).
2. Tap **Armed** if voice mode is not on. A listening cue (a tone, or the spoken word "Listening" if you chose spoken cues) plays when it is ready.
3. Say "Hey Isaac, set a timer for ten seconds." This runs on the phone and works even with the server off.
4. Say "Hey Isaac, tell me a short joke." This goes to your server and Claude. You should hear the reply, and the text appears in the chat.
5. If speech does not work yet, type a message in the chat box. A typed message takes the same path as speech, so it separates a server problem from a microphone one.

## Build the APK from source

You need JDK 17 and the Android SDK (compile SDK 35).

```bash
git clone https://github.com/filipvalica/wakelark.git
cd wakelark
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
./gradlew testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/wakelark.apk
```

The first build downloads the sherpa-onnx library into `app/libs/` and checks its SHA-256.

The `release` build type is signed only when a signing file exists (`WAKELARK_SIGNING`, see [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)). Without one, `assembleRelease` builds an unsigned APK that does not install until you sign it. To make your own release build, create a keystore outside the repository and point `WAKELARK_SIGNING` at it. Phones refuse to update an app signed with a different key, so keep the keystore safe. Details and build-time defaults (server address, vocabulary): [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

## Updating

- **Server.** Pull the repository and restart the bridge (`systemctl --user restart wakelark-bridge`). Conversations survive a restart. If you use your own copy of the voice prompt, compare it with `server/prompt/voice-prompt.md` after an update, since new features add new tags.
- **App.** Pull the repository, build the APK again and install it over the old one. Settings and chat history are kept as long as it is signed with the same key.
