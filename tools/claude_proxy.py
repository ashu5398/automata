#!/usr/bin/env python3
"""
OpenAI-compatible front for the Claude Code CLI, so Automata can use `claude -p` as its planner.

    python3 tools/claude_proxy.py            # listens on 127.0.0.1:11435
    adb reverse tcp:11435 tcp:11435          # let the phone reach it over USB

In the app: Base URL http://127.0.0.1:11435/v1, no API key, planner model "sonnet" (or "haiku",
"opus", or a full model id). Every request starts one `claude -p` process with all tools off:
Claude only reads the prompt and the screenshot and writes text back.

What this sends off the Mac: the task, the on-screen element list and any screenshot go to
Anthropic through your Claude Code login. Nothing else on this machine is exposed: the server
binds to localhost only.
"""
import json
import os
import subprocess
import sys
import tempfile
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST, PORT = "127.0.0.1", int(os.environ.get("PORT", "11435"))
TIMEOUT_S = 120
# An empty directory: no CLAUDE.md, no project settings, nothing for the CLI to pick up.
WORKDIR = tempfile.mkdtemp(prefix="automata-claude-")


def flatten(messages):
    """OpenAI messages -> (system prompt, content blocks for one user turn).

    The CLI takes one user turn per run, so earlier turns are written out as a transcript.
    Only the newest screenshot is kept; older ones describe screens that are gone.
    """
    system, parts, image = [], [], None
    # A trailing assistant message is a prefill for local thinking models; Claude does not take one.
    if messages and messages[-1].get("role") == "assistant":
        messages = messages[:-1]
    for m in messages:
        role, content = m.get("role"), m.get("content")
        text = content
        if isinstance(content, list):
            text = "\n".join(p.get("text", "") for p in content if p.get("type") == "text")
            for p in content:
                if p.get("type") == "image_url":
                    url = p["image_url"]["url"]
                    if url.startswith("data:") and ";base64," in url:
                        head, data = url.split(";base64,", 1)
                        image = {"type": "base64", "media_type": head[5:] or "image/jpeg", "data": data}
        if role == "system":
            system.append(text)
        elif role == "assistant":
            parts.append("[You replied]\n" + text)
        else:
            parts.append(text)
    blocks = [{"type": "text", "text": "\n\n".join(parts)}]
    if image:
        blocks.append({"type": "image", "source": image})
    return "\n\n".join(system), blocks


def run_claude(model, system, blocks):
    cmd = [
        "claude", "-p",
        "--model", model,
        "--tools", "",                      # no Bash, no file access, no web: text in, text out
        "--strict-mcp-config",              # and no MCP servers
        "--input-format", "stream-json",
        "--output-format", "stream-json", "--verbose",
        "--no-session-persistence",
    ]
    if system:
        cmd += ["--system-prompt", system]
    line = json.dumps({"type": "user", "message": {"role": "user", "content": blocks}}) + "\n"
    p = subprocess.run(cmd, input=line, capture_output=True, text=True, cwd=WORKDIR, timeout=TIMEOUT_S)
    result, is_error = None, p.returncode != 0
    for raw in p.stdout.splitlines():
        try:
            j = json.loads(raw)
        except ValueError:
            continue
        if j.get("type") == "result":
            result = j.get("result") or ""
            is_error = is_error or bool(j.get("is_error"))
    if result is None:
        raise RuntimeError((p.stderr or p.stdout or "claude produced no output").strip()[:400])
    if is_error:
        raise RuntimeError(result[:400])
    return result


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else body.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path.rstrip("/").endswith("/models"):
            ids = ["haiku", "sonnet", "opus"]
            self._send(200, json.dumps({"object": "list", "data": [{"id": i, "object": "model"} for i in ids]}))
        else:
            self._send(200, json.dumps({"ok": True, "service": "automata claude proxy"}))

    def do_POST(self):
        if not self.path.rstrip("/").endswith("/chat/completions"):
            return self._send(404, json.dumps({"error": {"message": "unknown path"}}))
        try:
            req = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))))
            model = req.get("model") or "sonnet"
            system, blocks = flatten(req.get("messages", []))
            started = time.time()
            text = run_claude(model, system, blocks)
            has_image = any(b["type"] == "image" for b in blocks)
            print(f"[{time.strftime('%H:%M:%S')}] {model} {time.time() - started:.1f}s"
                  f"{' +image' if has_image else ''} -> {text[:160]!r}", flush=True)
        except subprocess.TimeoutExpired:
            return self._send(504, json.dumps({"error": {"message": f"claude took longer than {TIMEOUT_S}s"}}))
        except Exception as e:  # report every failure to the app as an API error
            print(f"[{time.strftime('%H:%M:%S')}] error: {e}", flush=True)
            return self._send(502, json.dumps({"error": {"message": str(e)}}))

        if req.get("stream"):
            # The CLI answer arrives whole, so the stream is one chunk and the terminator.
            chunk = {"choices": [{"index": 0, "delta": {"role": "assistant", "content": text}, "finish_reason": None}]}
            self._send(200, f"data: {json.dumps(chunk)}\n\ndata: [DONE]\n\n", "text/event-stream")
        else:
            body = {"choices": [{"index": 0, "message": {"role": "assistant", "content": text}, "finish_reason": "stop"}]}
            self._send(200, json.dumps(body))

    def log_message(self, *args):  # the lines above are the log
        pass


if __name__ == "__main__":
    print(f"Automata -> Claude Code proxy on http://{HOST}:{PORT}/v1  (Ctrl-C to stop)", flush=True)
    try:
        ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
    except KeyboardInterrupt:
        sys.exit(0)
