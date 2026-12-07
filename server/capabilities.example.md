# What this computer can do for the voice session

Copy to `capabilities.md` (next to `.env`, never committed) and fill in your own. The bridge
adds the first 6000 characters of this file to the voice prompt when a session starts, so the
assistant knows its reach on this machine instead of guessing (a running session keeps the
copy it started with; restart the bridge after editing). With no file, nothing is added. What the phone app itself can do (camera, texts, timers) is in
the app's Help screen; this file covers the computer side.

Read this before saying you cannot do something, or that something is not on file.

## Files
- The session works in: `<the folder you set as the Claude Code workdir>`
- Notes and documents it can read: `<folders>`. Before saying something is not on file,
  search the folder for that person, place or project.

## Tools you can run (and the exact command)
- `<what it does>`: `<command>`
- Never estimate what a tool can look up (drive times, prices, dates).
- Web lookup of a company's support number (for "find the support number for <company> and call it"): `<web search or fetch command>`; the reply ends with `[[do: call <number>]]`.

## Lists
- "Add <item> to the <list name> list": `<list command> add "<item>" --list "<list name>"`. Read a list back with `<list command> list --list "<list name>"`.
- Say the item back in one short sentence. If the item sounded like a misread, ask once before adding.
- When they give a time ("remind me at 5 to pick it up"), also end the reply with the phone's reminder: `[[do: remind me at 5 pm to pick up the order]]` (a delay or clock time up to 8 days ahead).

## What it cannot do here
- `<accounts or sites it has no access to>`
