"""
The two ways the bridge runs Claude Code.

1. The voice session: one long-lived `claude -p --input-format stream-json` process per
   conversation (bridge.Session builds its argv with session_args below). WHY long-lived:
   startup plus context load is several seconds of dead air on every turn, which is the
   dominant latency in a voice loop.
2. The camera look: one short, tool-less call per frame (look below), outside any session,
   so a frame never enters the conversation where it would be paid for on every later turn.

look() needs images in, which `claude -p` accepts only with `--input-format stream-json`;
that requires `--output-format stream-json --verbose`, so the answer is on the final
{"type": "result"} line. `--json-schema` constrains it into `structured_output`, with the
`result` text parsed as JSON as the fallback. `--tools=` removes the tool schemas (the
largest block of startup context) and `--setting-sources local` skips CLAUDE.md, hooks and
memory, which one glance at a frame has no use for. The prompt goes on stdin, never argv:
Linux caps a single argument at 128 KB.
"""
import json
import subprocess
import tempfile
import uuid

LOOK_ARGS = [
    "--tools=",
    "--disable-slash-commands",
    "--strict-mcp-config",
    "--setting-sources", "local",
    "--no-session-persistence",
    "--permission-prompts", "none",
    "--input-format", "stream-json",
    "--output-format", "stream-json", "--verbose",
]


def session_args(bin_path: str, model: str, prompt: str, session_id: str, resume: bool,
                 settings_json: str | None = None, permission_mode: str = "", extra: list[str] | None = None,
                 effort: str = "") -> list[str]:
    """argv for a voice session. --settings only when a hook is configured; otherwise the
    user's own Claude Code settings apply unchanged. --effort only when set: empty keeps
    Claude Code's default for the model."""
    args = [
        bin_path, "-p",
        "--input-format", "stream-json",
        "--output-format", "stream-json",
        "--include-partial-messages", "--verbose",
        # Each user line is echoed back when Claude Code starts on it: the bridge reads a turn's reply only after its
        # own echo, so a turn Claude Code started by itself (a task notification) cannot answer the next prompt.
        "--replay-user-messages",
        # Tools whose answer arrives later as a new turn nobody on the phone asked for (car test 2026-11-22).
        "--disallowedTools", "SendMessage,ListAgents,CrossSessionMessage,Monitor,ScheduleWakeup,CronCreate,RemoteTrigger",
        "--model", model,
        "--append-system-prompt", prompt,
    ]
    if settings_json:
        args += ["--settings", settings_json]
    if permission_mode:
        args += ["--permission-mode", permission_mode]
    if effort:
        args += ["--effort", effort]
    args += list(extra or [])
    args += ["--resume" if resume else "--session-id", session_id]
    return args


def look_cmd(bin_path: str, model: str, schema: dict, effort: str = "low") -> list[str]:
    cmd = [bin_path, "-p", "--model", model, *LOOK_ARGS, "--json-schema", json.dumps(schema)]
    if effort:
        cmd += ["--effort", effort]
    return cmd


def user_content(images, text: str):
    """The message content: the plain text, or with images the image blocks first and then the text. images: [(media_type, base64), ...]."""
    if not images:
        return text
    return [{"type": "image", "source": {"type": "base64", "media_type": m, "data": b}} for m, b in images] + [{"type": "text", "text": text}]


def user_line(content, uid: str | None = None) -> str:
    """One stream-json user message line; with --replay-user-messages its uuid comes back on the echo."""
    return json.dumps({"type": "user", "uuid": uid or str(uuid.uuid4()), "message": {"role": "user", "content": content}}) + "\n"


def user_message(images, text: str) -> str:
    return user_line(user_content(images, text))


def look(bin_path: str, images, prompt: str, schema: dict, model: str, timeout: float, effort: str = "low", env=None):
    """
    One image turn with a JSON-schema answer. Returns (answer_dict, result_event).
    Raises RuntimeError on a non-zero exit, no result line, an error result or an answer
    that is not a JSON object; subprocess.TimeoutExpired propagates. `env` is the child's
    environment (Config.child_env), so an API key from .env reaches this call too.
    """
    proc = subprocess.run(look_cmd(bin_path, model, schema, effort), input=user_message(images, prompt),
                          capture_output=True, text=True, timeout=timeout, cwd=tempfile.gettempdir(), env=env)
    if proc.returncode != 0:
        raise RuntimeError(f"claude -p rc={proc.returncode}: {(proc.stderr or proc.stdout or '')[-300:]}")
    result = None
    for line in (proc.stdout or "").splitlines():
        try:
            obj = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(obj, dict) and obj.get("type") == "result":
            result = obj
    if result is None:
        raise RuntimeError(f"claude -p gave no result line: {(proc.stdout or '')[-200:]}")
    if result.get("is_error"):
        raise RuntimeError(f"claude -p error result: {str(result)[:300]}")
    answer = result.get("structured_output")
    if not isinstance(answer, dict):
        text = (result.get("result") or "").strip()
        if text.startswith("```"):
            text = text.strip("`").removeprefix("json").strip()
        try:
            answer = json.loads(text)
        except json.JSONDecodeError:
            raise RuntimeError(f"look answer is not JSON: {text[:200]}") from None
    if not isinstance(answer, dict):
        raise RuntimeError(f"look answer is not an object: {str(answer)[:200]}")
    return answer, result
