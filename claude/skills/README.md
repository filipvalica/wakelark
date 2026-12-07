# Skills

Importable Claude Code skills for the voice assistant live here, one folder each, with a `SKILL.md` inside. 

## Included

- [takeanote](takeanote/SKILL.md): "take a note", "add a task", "remind me". Files notes into `WAKELARK_NOTES_DIR` (daily or by topic), tasks into the daily note, and hands reminders to the phone. Server setup copies it into your working folder.

Say "skill, take a note, ..." or just "take a note ...".

## Installing a skill

A skill is a folder. Copy it to one of the two places Claude Code looks:

- **For every project:** `~/.claude/skills/<skill-name>/`
- **For one project only:** `<project>/.claude/skills/<skill-name>/`, where `<project>` is the bridge's `workdir`, so only the voice session (and you, working in that folder) sees it.

```bash
cp -r claude/skills/<skill-name> ~/.claude/skills/
```

Claude Code picks up a new skill on the next session. The bridge starts a new session process after `idle_reap_minutes` of quiet or a restart (`systemctl --user restart wakelark-bridge`), and the app's New Session button starts a fresh conversation.

## Writing one

- Keep each skill self-contained: anything it needs (a script, a template) lives in its own folder and is referenced by a path relative to it.
- Write the instructions for a spoken conversation: short replies, no tables, ask one question at a time.
- Use generic examples, and put nothing personal in a skill meant for this repo.
