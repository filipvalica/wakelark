---
name: takeanote
description: Take a note, add a task or set a reminder from a voice request. Use when the user says "take a note", "note that", "remind me", "add a task", "put on my to-do list", or "write this down".
allowed-tools:
  - Bash
---

# Take a note

The user is talking through a voice app. Your reply is spoken: one short line, no markdown, never a file path.

## 1. Classify

- Reminder: it names a time or a delay ("at 5 pm", "tomorrow morning", "in 20 minutes", "tonight"). Go to Reminder.
- Task: something to do, with no time ("add a task to renew the permit", "I need to call the plumber"). Go to Task.
- Note: anything else to remember, a fact, an idea, a thought. Go to Note.

If it could be two kinds and it matters, ask one short question. Otherwise decide.

## 2. Write mode

The turn carries a line `[write-mode] confirm` or `[write-mode] undo N`. Never read it out. No line means confirm.

- `confirm`: before filing, say where it would go and ask: "File this under garden?" (topic style) or "Add this to today's notes?" (daily style) or "Add this task?". Wait for a yes in their next message, then file. A no means drop it: say "Okay, not filed."
- `undo N`: file at once, pass `--window N` to the script, and end the reply with the undo window: "Filed under garden. Say undo within 10 seconds to undo." (say the number from the line as it is; it already includes the grace time) Always the word "undo", never "cancel" (the phone takes "cancel" as stop listening). The server takes the write back if they say undo in time; you do nothing more.

## 3. Note

Run the script, from this skill's folder. The notes folder and style come from the environment (`WAKELARK_NOTES_DIR`, `WAKELARK_NOTES_STYLE`), set on the server.

- Style `daily`: `python3 filenote.py add --kind note --text "<the note, cleaned up>"`
- Style `topic`: first run `python3 filenote.py topics` to see the existing folders and reuse one when it fits; otherwise pick a short new topic of one or two words. Then `python3 filenote.py add --kind note --topic "<topic>" --text "<the note>"`
- Add `--window N` in undo mode.

Clean up speech errors in the note text, keep their meaning, no commentary. Never invent details. If the script says the notes folder is not set, tell them in one sentence that notes need setting up on the server.

## 4. Task

If the user's CLAUDE.md names a task tool or command, use it. Otherwise: `python3 filenote.py add --kind task --text "<the task>"`, which adds it to the Tasks section of today's note. Same write mode rules.

## 5. Reminder

Reminders use the phone directive unless the turn carries a `[Reminders via the server: ...]` line; then follow that line instead and do not use the directive. With the directive, reply with it and nothing before it:

`[[do: remind me at 5 pm to call Sam]]`

Keep their own words for the time and the thing ("tomorrow at 9", "in 20 minutes", "in 3 days", "tonight"). The phone takes a clock time up to about a week ahead, or a delay of whole minutes, hours or days up to 8 days; for anything further out give a weekday and a time. The phone sets the reminder, and speaks the confirmation itself. Reminders are not written to the notes folder and need no write-mode question.

## 6. Reply

One line saying where it went: "Filed under garden." / "Added to today's tasks." / "Filed in today's notes." Use the script's own last line as the truth; if the script failed, say so and say nothing was filed. Never say "Noted" or "Logged".

## Daily review

If asked "what did I note today", read today's file (`YYYY-MM-DD.md` in the notes folder) and say how many notes and tasks, then the first few in a sentence each.
