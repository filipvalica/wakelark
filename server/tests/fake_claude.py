#!/usr/bin/env python3
"""
A stand-in for the `claude` binary: speaks just enough stream-json for the bridge's Session.
Records each start (argv, cwd) as a line in $FAKE_CLAUDE_LOG. Each user message gets a reply
of two text blocks around a tool call, then a result line. A --resume of an id listed in
$FAKE_CLAUDE_PURGED fails the way Claude Code does for a deleted transcript. A message
containing "hang" never gets an answer; "crash" exits with an error.
Each start also records the ANTHROPIC_API_KEY and WAKELARK_NOTES_DIR it was given.
A set_model control request is answered like the real CLI (success, or an error when
$FAKE_CLAUDE_REFUSE_SET_MODEL is set); each turn's model is appended to "$FAKE_CLAUDE_LOG.turns".
"""
import json
import os
import sys
import time

with open(os.environ["FAKE_CLAUDE_LOG"], "a") as f:
    f.write(json.dumps({"argv": sys.argv[1:], "cwd": os.getcwd(), "api_key": os.environ.get("ANTHROPIC_API_KEY"),
                        "notes_dir": os.environ.get("WAKELARK_NOTES_DIR")}) + "\n")
if "--resume" in sys.argv and sys.argv[sys.argv.index("--resume") + 1] in os.environ.get("FAKE_CLAUDE_PURGED", ""):
    print("No conversation found with session ID", file=sys.stderr)
    sys.exit(1)


def out(obj):
    print(json.dumps(obj), flush=True)


def ev(e):
    out({"type": "stream_event", "event": e})


cost = 0.0
model = sys.argv[sys.argv.index("--model") + 1] if "--model" in sys.argv else None
for line in sys.stdin:
    msg = json.loads(line)
    if msg.get("type") == "control_request":
        ok = msg["request"]["subtype"] == "set_model" and not os.environ.get("FAKE_CLAUDE_REFUSE_SET_MODEL")
        if ok:
            model = msg["request"]["model"]
        out({"type": "control_response", "response": {
            "subtype": "success" if ok else "error", "request_id": msg["request_id"],
            **({"response": {"model": model}} if ok else {"error": "refused"})}})
        continue
    content = msg["message"]["content"]
    text = content if isinstance(content, str) else content[-1]["text"]
    if "stray" in text:  # a turn Claude Code started by itself (a task notification) before this message was read
        out({"type": "assistant", "message": {"content": [{"type": "text", "text": "Your message expired."}]}})
        out({"type": "result", "result": "Your message expired.", "total_cost_usd": cost})
    if "--replay-user-messages" in sys.argv:
        out({**msg, "isReplay": True})
    with open(os.environ["FAKE_CLAUDE_LOG"] + ".turns", "a") as f:
        f.write(json.dumps({"model": model, "text": text}) + "\n")
    if "hang" in text:  # a wedged process: no output, no exit
        time.sleep(600)
    if "crash" in text:
        print("simulated crash", file=sys.stderr)
        sys.exit(3)
    ev({"type": "content_block_start", "content_block": {"type": "text"}})
    ev({"type": "content_block_delta", "delta": {"type": "text_delta", "text": "Let me check."}})
    ev({"type": "content_block_start", "content_block": {"type": "tool_use", "name": "Bash"}})
    # With a [location] line in the message, act like an assistant that put the coordinates in a tool call.
    cmd = "ls" if "[location]" not in text else "maps-search --near 40.69000,-74.04000 --lat 40.69 --lng -74.04"
    out({"type": "assistant", "message": {"content": [{"type": "tool_use", "name": "Bash", "input": {"command": cmd}}]}})
    ev({"type": "content_block_start", "content_block": {"type": "text"}})
    ev({"type": "content_block_delta", "delta": {"type": "text_delta", "text": "All good."}})
    cost += 0.5
    out({"type": "result", "total_cost_usd": cost, "usage": {"input_tokens": 5, "output_tokens": 7}})
