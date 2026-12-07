# The Claude side

Wakelark is two halves. This page says which half does what, so a new feature lands in the right place and the app stays usable on its own.

## What the app does on the phone

Everything that has to be fast, private or work without the server:

- Listening: the wake phrase (an on-device model), speech recognition, deciding when you have finished a sentence.
- Speaking: text-to-speech, cues and tones, interrupting and moving around in a long reply.
- Phone commands that need no thinking: timers and the stopwatch, pausing or skipping media, photos and camera mode, calls, reading and replying to texts (always with a spoken yes before anything is sent).
- What leaves the phone: message sharing is off by default, and in "When I ask" mode messages go to the server only with the one question that asks about them.

None of this needs Claude. A phone with no server can still set timers, control media and handle texts.

## What Claude does on the server

Everything that needs judgment, your files or your tools. The bridge in [../server/](../server/README.md) runs a Claude Code session in a folder you choose, so the assistant has your CLAUDE.md, your skills and your tools:

- Answering questions and holding the conversation.
- Working with your files: notes, lists, documents, code, whatever the folder holds.
- Anything your Claude Code can already do: MCP servers, scripts you allow, web search.
- Asking the phone to act when a request reached it by mistake: a reply ending in `[[do: set a timer for ten minutes]]` makes the phone do it.

The bridge adds context the session cannot see on its own (the time, the app build, running timers, shared messages, what camera mode saw) as short tagged notes, explained to the model by [../server/prompt/voice-prompt.md](../server/prompt/voice-prompt.md).

## Where new work goes

- A phone feature (a new spoken command, a setting, audio behaviour) goes in the app, with a pure rule class and its tests.
- A new tag or note the bridge sends goes in the bridge, with a paragraph in the voice prompt so the model knows what it means.
- A workflow (keeping a journal, filing notes, a step-by-step guide, a daily review) goes in a skill in [skills/](skills/README.md), so anyone can import it into their own Claude Code without changing the app or the bridge.
- Anything about one person's setup (their projects, their folders, their names for things) stays out of this repo: it belongs in that person's CLAUDE.md, their private prompt copy, or their own skills.

## Skills by voice, notes and reminders

- "Skill, <name>, <message>" and "use the <name> skill, <message>" are resolved by the bridge against the skills installed on the server (see [../server/README.md](../server/README.md#skills-by-voice-and-notes)).
- [skills/takeanote](skills/takeanote/SKILL.md) handles notes, tasks and reminders. Its settings are in the server `.env` (`WAKELARK_NOTES_DIR`, `WAKELARK_NOTES_STYLE`) and the app's write setting (`x-write-mode`). `python3 -m wakelark_bridge setup` copies it into your working folder.
- Reminders live on the phone: the skill answers with `[[do: remind me at 5 pm to call Sam]]`.
