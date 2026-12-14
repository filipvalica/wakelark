# Third-party and bundled media

Every non-code file Wakelark ships, where it came from and under what license. Cue sounds are listed separately in [SOUNDS.md](SOUNDS.md). Library dependencies are declared in `app/build.gradle.kts` and come with their own licenses through Maven: AndroidX (including ConstraintLayout, CameraX, Preference and Security Crypto), Material Components, OkHttp, Markwon and kotlinx-coroutines. Only sherpa-onnx and OpenCV are described below. JUnit and org.json are used by the unit tests and are not shipped in the app.

Status words used below: **Confirmed** means the license is stated by the component's own source or its download page. **By record** means the project's history says where it came from, but the file has not been re-checked against the source. **Unknown** means nobody recorded it; such files must be checked or replaced before a release.

## Libraries, models and web assets

| Item | Location | Source | License | Status |
|---|---|---|---|---|
| sherpa-onnx 1.13.8 AAR (bundles ONNX Runtime) | `app/libs/`, downloaded at build time and checked against a SHA-256 (`app/build.gradle.kts`), not kept in git | https://github.com/k2-fsa/sherpa-onnx | Apache-2.0. The bundled ONNX Runtime is MIT | Confirmed from upstream |
| Keyword model `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01`: `encoder-*.onnx`, `decoder-*.onnx`, `joiner-*.onnx`, `tokens.txt`, `bpe.vocab` | `app/src/main/assets/kws/` | sherpa-onnx pretrained keyword spotting models (zipformer trained on GigaSpeech) | Apache-2.0 for the model weights. The model was trained on GigaSpeech (see Notices) | By record (README and the wake word code); GigaSpeech terms read 2026-12-11 |
| OpenCV 4.14.0 (`org.opencv:opencv`, scene tracking for live boxes) | Maven dependency in `app/build.gradle.kts`, not kept in git | https://opencv.org | Apache-2.0 | Confirmed from upstream |
| Leaflet 1.9.4 (`leaflet.js`, `leaflet.css`, place picker) | `app/src/main/assets/picker/` | https://leafletjs.com | BSD-2-Clause | Confirmed from upstream |
| `keywords.txt` | `app/src/main/assets/kws/` | Written for this project: the wake phrase tokenized several ways | Same as the app | Project's own |
| `wake_keywords_golden.txt` | `app/src/test/resources/` | Test fixture written for this project | Same as the app | Project's own |

## Build tooling

| Item | Location | Source | License | Status |
|---|---|---|---|---|
| Gradle wrapper (`gradle-wrapper.jar`, `gradlew`, `gradlew.bat`, `gradle-wrapper.properties`) | `gradle/wrapper/`, repo root | https://gradle.org | Apache-2.0 | By record; the jar's checksum is not pinned here |

## Icons

| Item | Location | Source | License | Status |
|---|---|---|---|---|
| Launcher icon: a lark in song with two sound waves. Foreground `ic_launcher_foreground.xml`, themed layer `ic_launcher_monochrome.xml`, adaptive definitions `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` | `app/src/main/res/drawable/`, `app/src/main/res/mipmap-anydpi-v26/` | Drawn for this project on 2026-10-29 as VectorDrawable path data. No outside artwork, no PNGs (minSdk 26 has adaptive icons everywhere, so no legacy bitmaps are needed). It replaces the earlier robot icon from UXWing, whose terms forbid redistribution; that icon and its PNGs were removed | Same as the app | Project's own |
| Launcher icon background | `res/drawable/ic_launcher_background.xml` | A plain color fill | Same as the app | Project's own |
| Settings icons: `ic_set_*.xml` (battery, bug report, call, camera, chat, check circle, chevron right, cloud, expand more, hearing, info, location, lock, mic, notifications, palette, phone android, shield, tune, volume up, warning) | `res/drawable/` | Path data matches the Material Icons of the same names | Apache-2.0 | By comparison of the path data with the published icons |
| Chat and audio icons: `ic_chat_image.xml`, `ic_chat_mic_off.xml`, `ic_chat_send.xml`, `ic_play.xml`, `ic_pause.xml`, `ic_search.xml` | `res/drawable/` | Material Icons (image, mic off, send, play arrow, pause, search) | Apache-2.0 | By comparison of the path data with the published icons |
| `ic_menu_lines.xml` (three lines), `ic_stop_square.xml` | `res/drawable/` | Drawn for this project | Same as the app | Project's own |
| `ic_alarm_clock.xml`, `ic_bell.xml`, `ic_flag.xml`, `ic_hourglass.xml`, `ic_stopwatch.xml`, `ic_trash.xml` | `res/drawable/` | Material Icons (alarm, notifications none, flag, hourglass empty, timer outlined, delete outline); the Android exports of the same paths, coordinates rounded slightly differently in the bell | Apache-2.0 | By comparison of the path data with the published icons (2026-12-11) |
| Other drawables (`bg_*`, `swatch_*`, `notification_dot`) | `res/drawable/` | Simple shapes and colors written for this project | Same as the app | Project's own |

## Fonts

None bundled; the app uses the system fonts.

## Build tooling

The Gradle wrapper jar (`gradle/wrapper/gradle-wrapper.jar`, SHA-256 `0336f591bc0ec9aa0c9988929b93ecc916b3c1d52aed202c7381db144aa0ef15`) is the official jar Gradle published for 8.3 and 8.4 (checked against services.gradle.org on 2026-12-11). It downloads Gradle 8.7, whose SHA-256 is pinned as `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties`, so the build stops if the download differs.

## Not yet checked

Nothing open as of 2026-12-11.

## Notices

Leaflet 1.9.4 (assets/picker/leaflet.js and leaflet.css): Copyright Vladimir Agafonkin and CloudMade, BSD 2-Clause (Confirmed from upstream). The place picker shows OpenStreetMap tiles (map data by OpenStreetMap contributors, ODbL) and searches with the Open-Meteo geocoding API (free for non-commercial use, no key). It also looks up US zip codes with api.zippopotam.us and names a tapped location with api.bigdatacloud.net; neither needs a key.

sherpa-onnx and its pretrained models: Copyright the sherpa-onnx (k2-fsa) authors, licensed under the Apache License, Version 2.0: https://www.apache.org/licenses/LICENSE-2.0

GigaSpeech: the keyword model was trained by the sherpa-onnx authors on GigaSpeech (SpeechColab). The GigaSpeech code and transcripts are Apache-2.0. Its audio comes from audiobooks, podcasts and YouTube, which SpeechColab does not own, and access to the audio is granted only for non-commercial research and education. Wakelark ships none of that audio, only the trained model weights, which their authors publish under Apache-2.0. Wakelark is free and non-commercial. Anyone planning commercial use should judge for themselves whether the dataset terms reach a model trained on it, or swap in a keyword model trained on other data.

Material Icons: Copyright Google LLC, licensed under the Apache License, Version 2.0.
