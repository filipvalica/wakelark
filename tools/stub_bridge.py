#!/usr/bin/env python3
"""
A scripted stand-in for the voice bridge, for tools/emu-smoke.sh. Standard library only.

It speaks just enough of the bridge's HTTP API for the app to run against it:

  GET  /health        {"ok": true}   (the connection indicator)
  POST /v1/warm       {"state": "warm"}
  POST /v1/state      records the phone-state document the app sends
  POST /v1/responses  streams a scripted reply as OpenResponses SSE
  POST /v1/diag, /v1/wakeclip, /v1/inbox, /v1/look   accepted and ignored

The reply to a turn is chosen by the words the app sent. An utterance of the form
"stubtest <n>" gets the n-th directive example as "Okay. [[do: <phrase>]]"; any other
utterance gets a plain sentence. The examples are the [[do: ...]] forms taught in the
bridge prompt file (--prompt, default server/prompt/voice-prompt.md), with placeholders such as
<app> filled in, so the smoke test follows the prompt without a second list to keep.

  GET /_stub/requests   JSON list of what the app sent: path, headers of interest, utterance
  POST /_stub/script    {"rules": [{"match": "regex on the utterance", "reply": "text", "delay": 6}]}: answers a card step's words
                        with that reply before the stubtest forms are tried; an empty list clears (tools/emu_card.py); "delay"
                        holds the reply that many seconds first, so the phone is still thinking (emu-smoke 7c)
  GET /_stub/forms      JSON list of the directive examples, in "stubtest <n>" order

  python3 tools/stub_bridge.py --port 8099 [--prompt server/prompt/voice-prompt.md]
"""
import argparse
import json
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

DIRECTIVE = re.compile(r"\[\[\s*do:\s*([^\]]+?)\s*\]\]", re.IGNORECASE)

# Placeholder in a prompt example -> something a real person would say there.
FILL = [
    (re.compile(r"<name, full address>"), "the hardware store, 12 Main Street"),
    (re.compile(r"<(?:their|his|her) question>"), "what is this"),
    (re.compile(r"<query>"), "some jazz"),
    (re.compile(r"<app>"), "Spotify"),
    (re.compile(r"<[^>]*>"), "something"),
]


def directive_examples(prompt_text: str) -> list[str]:
    """Every distinct [[do: ...]] phrase the prompt teaches, in order, placeholders filled."""
    seen, out = set(), []
    for m in DIRECTIVE.finditer(prompt_text):
        phrase = m.group(1).strip()
        if "..." in phrase or phrase.lower() in ("x",):
            continue  # "[[do: ...]]" and "do not use [[do: remind ...]]" are not examples
        for pat, fill in FILL:
            phrase = pat.sub(fill, phrase)
        if phrase.lower() not in seen:
            seen.add(phrase.lower())
            out.append(phrase)
    return out


class Stub:
    def __init__(self, forms: list[str]):
        self.forms = forms
        self.requests: list[dict] = []
        self.rules: list[tuple[re.Pattern, str, float]] = []  # (utterance regex, reply, delay s) set by tools/emu_card.py per card step
        self.lock = threading.Lock()

    def set_rules(self, rules: list[dict]) -> None:
        with self.lock:
            self.rules = [(re.compile(r["match"], re.I), r["reply"], float(r.get("delay") or 0)) for r in rules]

    def record(self, entry: dict):
        with self.lock:
            self.requests.append(entry)

    def reply_for(self, utterance: str) -> str:
        with self.lock:
            for pat, reply, _ in self.rules:
                if pat.search(utterance):
                    return reply
        m = re.search(r"stubtest\s+(\d+)", utterance.lower())
        if m and int(m.group(1)) < len(self.forms):
            return f"Okay. [[do: {self.forms[int(m.group(1))]}]]"
        return "This is the stub bridge. Nothing else is wired up."

    def delay_for(self, utterance: str) -> float:
        """Seconds to hold the reply: the first matching rule's delay, else none."""
        with self.lock:
            return next((d for pat, _, d in self.rules if pat.search(utterance)), 0.0)


def utterance_of(body: dict) -> str:
    """The user's words from an OpenResponses request body (a string, or a list of messages)."""
    inp = body.get("input")
    if isinstance(inp, str):
        return inp
    parts = []
    for item in inp if isinstance(inp, list) else []:
        content = item.get("content") if isinstance(item, dict) else None
        if isinstance(content, str):
            parts.append(content)
        for c in content if isinstance(content, list) else []:
            if isinstance(c, dict) and c.get("type") in ("input_text", "text"):
                parts.append(str(c.get("text", "")))
    return " ".join(parts)


def make_handler(stub: Stub):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"
        timeout = 30

        def log_message(self, fmt, *args):
            sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

        def _json(self, code: int, payload) -> None:
            data = json.dumps(payload).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def _body(self) -> bytes:
            n = int(self.headers.get("Content-Length") or 0)
            return self.rfile.read(n) if n else b""

        def do_GET(self):
            path = self.path.split("?")[0]
            if path in ("/health", "/v1/health", "/"):
                return self._json(200, {"ok": True, "stub": True})
            if path == "/_stub/requests":
                with stub.lock:
                    return self._json(200, list(stub.requests))
            if path == "/_stub/forms":
                return self._json(200, stub.forms)
            self._json(404, {"error": "not found"})

        def do_POST(self):
            path = self.path.split("?")[0]
            raw = self._body()
            try:
                body = json.loads(raw) if raw else {}
            except ValueError:
                body = {}
            entry = {"path": path, "at": time.time(), "bytes": len(raw),
                     "app_version": self.headers.get("x-app-version"),
                     "state_hash": self.headers.get("x-state-hash")}
            if path == "/v1/responses":
                said = utterance_of(body)
                entry["utterance"] = said
                stub.record(entry)
                time.sleep(stub.delay_for(said))
                return self._stream(stub.reply_for(said))
            if path == "/v1/state":
                entry["keys"] = sorted(body) if isinstance(body, dict) else []
                stub.record(entry)
                return self._json(200, {"ok": True, "hash": (body.get("hash") if isinstance(body, dict) else None)})
            if path == "/_stub/script":  # {"rules": [{"match": regex, "reply": text}]}; an empty list clears
                try:
                    stub.set_rules(body.get("rules", []))
                except (re.error, KeyError, TypeError, AttributeError) as e:
                    return self._json(400, {"error": f"bad rules: {type(e).__name__}"})
                return self._json(200, {"ok": True, "rules": len(stub.rules)})
            stub.record(entry)
            if path == "/v1/warm":
                return self._json(200, {"state": "warm"})
            if path in ("/v1/diag", "/v1/wakeclip", "/v1/inbox", "/v1/inbox/clear", "/v1/look"):
                return self._json(200, {"ok": True})
            self._json(404, {"error": "not found"})

        def _stream(self, reply: str) -> None:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.end_headers()
            rid = f"resp_stub_{int(time.time() * 1000)}"
            events = [("response.created", {"type": "response.created", "id": rid})]
            # A few words per delta, the way the real bridge streams.
            words = reply.split(" ")
            for i in range(0, len(words), 3):
                chunk = " ".join(words[i:i + 3]) + (" " if i + 3 < len(words) else "")
                events.append(("response.output_text.delta", {"type": "response.output_text.delta", "delta": chunk}))
            events.append(("response.completed", {"type": "response.completed", "id": rid,
                                                  "response": {"id": rid, "status": "completed"}}))
            try:
                for name, data in events:
                    self.wfile.write(f"event: {name}\ndata: {json.dumps(data)}\n\n".encode())
                    self.wfile.flush()
                    time.sleep(0.03)
            except OSError:
                pass

    return Handler


def main() -> int:
    here = Path(__file__).resolve().parent
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--port", type=int, default=8099)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--prompt", default=str(here.parent / "server" / "prompt" / "voice-prompt.md"))
    args = ap.parse_args()
    forms = directive_examples(Path(args.prompt).read_text())
    if not forms:
        print(f"stub_bridge: no [[do: ...]] examples in {args.prompt}", file=sys.stderr)
        return 2
    srv = ThreadingHTTPServer((args.host, args.port), make_handler(Stub(forms)))
    print(f"stub_bridge: {len(forms)} directive forms, listening on {args.host}:{args.port}", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
