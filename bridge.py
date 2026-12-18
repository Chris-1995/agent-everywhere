#!/usr/bin/env python3
"""Bridge between the voice app and the running opencode service.

The app talks only to this service. It knows the sessions, keeps the channel
profile per session and hands sentences to opencode. Audio and speech follow
later (see README).

Why subprocesses instead of HTTP: `opencode api` brings the login to the
service. The call costs about 0.5 s, a new agent process costs 40 s. For a
voice round that is the difference between usable and unusable.

Start:  python3 bridge.py [--port 8787] [--host 127.0.0.1]
"""

from __future__ import annotations

import argparse
import gzip
import json
import os
import subprocess
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

STATE = Path(os.environ.get("AGENT_EVERYWHERE_STATE", Path.home() / ".local/share/agent-everywhere"))
META = STATE / "meta"
CARDS = STATE / "cards"
OPENCODE = os.environ.get("OPENCODE_BIN", "opencode")
TIMEOUT = 30

CHANNELS = {
    "notebook": {
        "label": "Notebook, treadmill",
        "inputs": ["microphone", "camera"],
        "outputs": ["speaker", "screen"],
        "rules": ["longer explanations allowed", "details on the screen", "read gestures"],
    },
    "phone": {
        "label": "Phone, on the move",
        "inputs": ["microphone"],
        "outputs": ["speaker", "screen:small"],
        "rules": ["keep it short", "one thing at a time", "ask instead of guessing"],
    },
    "car": {
        "label": "Car, speakerphone",
        "inputs": ["microphone:narrowband"],
        "outputs": ["speaker"],
        "rules": ["at most two sentences", "no lists, no tables", "ask only when needed"],
    },
}


# ---------------------------------------------------------------- opencode

def _api(*args: str, body: dict | None = None) -> tuple[int, dict | list | str]:
    """One call against the running service through `opencode api`."""
    cmd = [OPENCODE, "api", *args]
    if body is not None:
        cmd += ["-d", json.dumps(body)]
    try:
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=TIMEOUT)
    except subprocess.TimeoutExpired:
        return 504, {"error": "opencode does not respond"}
    raw = out.stdout.strip()
    err = out.stderr.strip()
    status = None
    if err.startswith("HTTP "):
        try:
            status = int(err.split()[1])
        except (IndexError, ValueError):
            status = 500
    elif raw.startswith("HTTP "):
        first, _, rest = raw.partition("\n")
        try:
            status = int(first.split()[1])
        except (IndexError, ValueError):
            status = 500
        raw = rest.strip()
    if status is None:
        status = 200 if out.returncode == 0 else 500
    try:
        return status, json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        return status, raw


def list_sessions(limit: int = 20) -> list[dict]:
    status, data = _api("GET", "/api/session")
    if status != 200 or not isinstance(data, dict):
        return []
    raw = data.get("data") or []
    raw.sort(key=lambda s: (s.get("time") or {}).get("updated") or 0, reverse=True)
    result = []
    for s in raw[:limit]:
        ts = s.get("time") or {}
        result.append({
            "id": s.get("id"),
            "title": s.get("title") or "(untitled)",
            "agent": s.get("agent"),
            "updated": ts.get("updated"),
            "channel": get_channel(s.get("id", "")).get("channel"),
        })
    return result


def create_session(title: str, agent: str = "general") -> tuple[int, dict]:
    return _api("POST", "/api/session", body={"title": title, "agent": agent})


def send_sentence(sid: str, text: str) -> tuple[int, dict]:
    return _api("POST", f"/api/session/{sid}/prompt", body={"text": text})


def delete_session(sid: str) -> tuple[int, dict]:
    return _api("DELETE", f"/api/session/{sid}")


def session_history(sid: str, limit: int = 50) -> tuple[int, dict | list | str]:
    return _api("GET", f"/api/session/{sid}/message?order=asc&limit={limit}")


def _message_time(msg: dict):
    ts = msg.get("time")
    return ts.get("created") if isinstance(ts, dict) else ts


def chat_turns(raw: list) -> list[dict]:
    """User and assistant turns oldest first, only role, text and time."""
    turns = []
    for msg in raw:
        if not isinstance(msg, dict):
            continue
        kind = msg.get("type")
        if kind == "user":
            text = msg.get("text")
            if text is None:
                text = (msg.get("payload") or {}).get("text") or ""
            turns.append({"role": "user", "text": text, "time": _message_time(msg)})
        elif kind == "assistant":
            text = "".join(
                part.get("text") or ""
                for part in (msg.get("content") or [])
                if isinstance(part, dict) and part.get("type") == "text"
            )
            turns.append({"role": "assistant", "text": text, "time": _message_time(msg)})
    return turns


# ------------------------------------------------------------ channel profile

def _safe_sid(sid: str) -> str:
    return "".join(c for c in sid if c.isalnum() or c in "_-")


def _meta_path(sid: str) -> Path:
    return META / f"{_safe_sid(sid)}.json"


def _card_path(sid: str) -> Path:
    return CARDS / f"{_safe_sid(sid)}.json"


def get_channel(sid: str) -> dict:
    path = _meta_path(sid)
    if path.exists():
        try:
            return json.loads(path.read_text())
        except json.JSONDecodeError:
            pass
    return {}


def set_channel(sid: str, profile: dict) -> dict:
    name = profile.get("channel") or "phone"
    if name not in CHANNELS:
        name = "phone"
    preset = dict(CHANNELS[name])
    inputs = profile.get("inputs")
    if isinstance(inputs, list):
        preset["inputs"] = [i for i in inputs if isinstance(i, str)]
    data = {
        "channel": name,
        "label": preset["label"],
        "inputs": preset["inputs"],
        "outputs": preset["outputs"],
        "rules": preset["rules"],
        "device": profile.get("device") or "",
        "feature": profile.get("feature") or "",
        "changed": int(time.time()),
    }
    META.mkdir(parents=True, exist_ok=True)
    _meta_path(sid).write_text(json.dumps(data, ensure_ascii=False, indent=2))
    return data


def context_card(sid: str) -> str:
    """Compact card put in front of every sentence."""
    c = get_channel(sid)
    if not c:
        return ""
    parts = [
        f"channel: {c['channel']}",
        f"inputs: {', '.join(c['inputs'])}",
        f"outputs: {', '.join(c['outputs'])}",
    ]
    if c.get("device"):
        parts.append(f"device: {c['device']}")
    if c.get("feature"):
        parts.append(f"feature: {c['feature']}")
    parts.append("rules: " + "; ".join(c["rules"]))
    return "[context card " + " | ".join(parts) + "]"


# ------------------------------------------------------------ decision card

def get_card(sid: str) -> dict | None:
    path = _card_path(sid)
    if not path.exists():
        return None
    try:
        card = json.loads(path.read_text())
    except json.JSONDecodeError:
        return None
    return card if isinstance(card, dict) else None


def set_card(sid: str, card: dict) -> dict:
    CARDS.mkdir(parents=True, exist_ok=True)
    _card_path(sid).write_text(json.dumps(card, ensure_ascii=False, indent=2))
    return card


# ---------------------------------------------------------------- HTTP

class Handler(BaseHTTPRequestHandler):
    server_version = "agent-everywhere/0.1"

    def _send(self, code: int, data, use_gzip: bool = False) -> None:
        raw = data if isinstance(data, bytes) else json.dumps(
            data, ensure_ascii=False).encode()
        if use_gzip:
            raw = gzip.compress(raw)
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        if use_gzip:
            self.send_header("Content-Encoding", "gzip")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _read(self) -> dict:
        length = int(self.headers.get("Content-Length") or 0)
        if not length:
            return {}
        try:
            return json.loads(self.rfile.read(length) or b"{}")
        except json.JSONDecodeError:
            return {}

    def log_message(self, fmt, *args):  # stay quiet
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    # -- routes
    def do_GET(self):
        path = urlparse(self.path)
        parts = [p for p in path.path.split("/") if p]

        if parts == ["health"]:
            return self._send(200, {"ok": True, "state": str(STATE), "channels": list(CHANNELS)})

        if parts == ["sessions"]:
            limit = int((parse_qs(path.query).get("limit") or ["20"])[0])
            return self._send(200, {"sessions": list_sessions(limit)})

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "channel":
            return self._send(200, get_channel(parts[1]) or {"channel": None})

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "card":
            card = get_card(parts[1])
            if card is None:
                return self._send(404, {"error": "no card for session"})
            encodings = self.headers.get("Accept-Encoding", "")
            wants_gzip = any(
                part.split(";")[0].strip().lower() == "gzip"
                for part in encodings.split(",")
            )
            return self._send(200, card, use_gzip=wants_gzip)

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "history":
            try:
                limit = int((parse_qs(path.query).get("limit") or ["50"])[0])
            except ValueError:
                return self._send(400, {"error": "limit must be a number"})
            status, response = session_history(parts[1], limit)
            if status != 200:
                return self._send(status, response)
            raw = response.get("data") if isinstance(response, dict) else []
            return self._send(200, {"messages": chat_turns(raw or [])})

        return self._send(404, {"error": "unknown path"})

    def do_POST(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        data = self._read()

        if parts == ["sessions"]:
            title = (data.get("title") or "").strip() or "Voice session"
            status, response = create_session(title, data.get("agent") or "general")
            if status == 200 and isinstance(response, dict):
                new = (response.get("data") or {}).get("id")
                if new and data.get("channel"):
                    set_channel(new, {"channel": data["channel"], "device": data.get("device")})
                return self._send(200, {"id": new})
            return self._send(status, response)

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "say":
            sid, text = parts[1], (data.get("text") or "").strip()
            if not text:
                return self._send(400, {"error": "text missing"})
            card = context_card(sid)
            status, response = send_sentence(sid, f"{card}\n\n{text}" if card else text)
            return self._send(status, {"accepted": status in (200, 201), "response": response})

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "channel":
            return self._send(200, set_channel(parts[1], data))

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "card":
            if not isinstance(data, dict) or not isinstance(data.get("questions"), list):
                return self._send(400, {"error": "card must be an object with a questions list"})
            return self._send(200, set_card(parts[1], data))

        return self._send(404, {"error": "unknown path"})

    def do_DELETE(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        if len(parts) == 2 and parts[0] == "sessions":
            status, response = delete_session(parts[1])
            for path in (_meta_path(parts[1]), _card_path(parts[1])):
                try:
                    path.unlink(missing_ok=True)
                except OSError:
                    pass
            return self._send(200 if status < 400 else status, {"deleted": status < 400})
        return self._send(404, {"error": "unknown path"})


def main() -> int:
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8787)
    a = p.parse_args()
    META.mkdir(parents=True, exist_ok=True)
    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    print(f"agent-everywhere on http://{a.host}:{a.port}  (state: {STATE})", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("stopped")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
