# Changelog

## Unreleased

## 0.86

- GET /apk is served without a token, so a first install and a bookmark work.
- A multi-line alert reaches the chat, and the phone's alert reads whole, not just its first line.
- The wake phrase over a reply starts from the gain the reply mic last needed, not the idle mic's.
- Two test-mode switches for the desk rig, off by default: send audio clips of missed wakes over a reply, and try the plain mic over a reply.
- docs/CAPABILITIES.md checked against the code and published.
- The release build keeps the wake-word library's classes, so the wake word works in the signed APK.
- The Gradle download is checked against a pinned SHA-256. Third-party licence points closed (docs/THIRD-PARTY.md).

## 0.85

- Internal restructure of the voice service into smaller classes; no change in behaviour.
- Reply controls: pause, resume, go back, skip ahead over a long reply, and repeat that after it ends. With talk-over off, say the wake phrase first.
- First public source release.
