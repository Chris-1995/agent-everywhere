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
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

STATE = Path(os.environ.get("AGENT_EVERYWHERE_STATE", Path.home() / ".local/share/agent-everywhere"))
META = STATE / "meta"
CARDS = STATE / "cards"
OPENCODE = os.environ.get("OPENCODE_BIN", "opencode")
# Software-factory worktrees live under this root; sessions run there come from
# `opencode run` with no agent set on the session.
FACTORY_WORKSPACES = os.environ.get("SOFTWARE_FACTORY_WORKSPACES", "/mnt/oc-storage/factory")
TIMEOUT = 30
WAIT_TIMEOUT = 120
HISTORY_WORKERS = 16

# Per-session message previews keyed by (session updated, limit). The updated
# timestamp comes from opencode itself, so a new turn makes the key miss.
_HISTORY_CACHE: dict[str, tuple[tuple[int, int], list[dict]]] = {}
# Derived titles for blank/generic opencode titles, keyed by session updated.
_TITLE_CACHE: dict[str, tuple[int, str]] = {}
# Bumped on every invalidation so an in-flight fetch cannot repopulate a
# preview after a say, decision or delete landed.
_HISTORY_CACHE_GEN: dict[str, int] = {}
_HISTORY_CACHE_LOCK = threading.Lock()

SESSION_KINDS = ("general", "decision", "work", "factory")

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

def _api(*args: str, body: dict | None = None,
         timeout: int = TIMEOUT) -> tuple[int, dict | list | str]:
    """One call against the running service through `opencode api`."""
    cmd = [OPENCODE, "api", *args]
    if body is not None:
        cmd += ["-d", json.dumps(body)]
    try:
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return 504, {"error": f"opencode does not respond within {timeout} s"}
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


def _in_factory_workspace(session: dict) -> bool:
    location = session.get("location")
    if not isinstance(location, dict):
        return False
    directory = location.get("directory")
    if not isinstance(directory, str) or not directory.strip():
        return False
    directory = os.path.normpath(directory.strip())
    root = os.path.normpath(FACTORY_WORKSPACES)
    return directory == root or directory.startswith(root + os.sep)


def session_kind(sid: str, session: dict) -> str:
    """Icon kind for the session list and chat header.

    An open decision card makes it "decision". Sessions in the software-factory
    workspace are "factory" (their `opencode run` sessions have no agent). Otherwise
    the opencode agent name is used when it is one of the four kinds; unknown or
    missing names fall back to "general".
    """
    if get_card(sid) is not None:
        return "decision"
    if _in_factory_workspace(session):
        return "factory"
    agent = session.get("agent")
    if isinstance(agent, str):
        agent = agent.strip().lower()
        if agent in SESSION_KINDS:
            return agent
    return "general"


def content_title(turns: list[dict]) -> str:
    """First non-empty user line, used when opencode left the session title blank."""
    for turn in turns:
        if turn.get("role") != "user":
            continue
        text = (turn.get("text") or "").strip()
        if text.startswith("[context card "):
            _, _, text = text.partition("\n")
            text = text.strip()
        for line in text.splitlines():
            line = " ".join(line.split())
            if line:
                return line[:60].rstrip()
    return ""


GENERIC_TITLES = {"voice session", "voice chat"}


def _stored_title(session: dict) -> str:
    title = (session.get("title") or "").strip()
    if title and title.lower() not in GENERIC_TITLES:
        return title
    return ""


def _derive_title(sid: str, updated) -> str:
    """Title from the first user line, cached by the session's updated timestamp."""
    key = None
    generation = 0
    if isinstance(updated, int) and not isinstance(updated, bool) and updated > 0:
        key = updated
        with _HISTORY_CACHE_LOCK:
            generation = _HISTORY_CACHE_GEN.get(sid, 0)
            cached = _TITLE_CACHE.get(sid)
            if cached is not None and cached[0] == key:
                return cached[1]
    status, response = session_history(sid, limit=5)
    if status != 200 or not isinstance(response, dict):
        return ""
    raw = response.get("data")
    title = content_title(chat_turns(raw if isinstance(raw, list) else []))
    if key is not None:
        with _HISTORY_CACHE_LOCK:
            if _HISTORY_CACHE_GEN.get(sid, 0) == generation:
                cached = _TITLE_CACHE.get(sid)
                if cached is None or cached[0] <= key:
                    _TITLE_CACHE[sid] = (key, title)
    return title


def session_title(sid: str, session: dict) -> str:
    title = _stored_title(session)
    if title or not sid:
        return title
    return _derive_title(sid, (session.get("time") or {}).get("updated"))


def list_sessions(limit: int = 20) -> list[dict]:
    status, data = _api("GET", "/api/session")
    if status != 200 or not isinstance(data, dict):
        return []
    raw = data.get("data") or []
    raw.sort(key=lambda s: (s.get("time") or {}).get("updated") or 0, reverse=True)
    result = []
    for s in raw[:limit]:
        ts = s.get("time") or {}
        sid = s.get("id") or ""
        result.append({
            "id": s.get("id"),
            "title": _stored_title(s),
            "agent": s.get("agent"),
            "kind": session_kind(sid, s),
            "updated": ts.get("updated"),
            "channel": get_channel(sid).get("channel"),
        })
    return result


def _history_cache_get(sid: str, key: tuple[int, int]) -> tuple[list[dict] | None, int]:
    with _HISTORY_CACHE_LOCK:
        generation = _HISTORY_CACHE_GEN.get(sid, 0)
        cached = _HISTORY_CACHE.get(sid)
        if cached is not None and cached[0] == key:
            return cached[1], generation
    return None, generation


def _history_cache_set(
    sid: str,
    key: tuple[int, int],
    messages: list[dict],
    generation: int,
) -> None:
    with _HISTORY_CACHE_LOCK:
        if _HISTORY_CACHE_GEN.get(sid, 0) != generation:
            return
        cached = _HISTORY_CACHE.get(sid)
        if cached is not None and cached[0][0] > key[0]:
            return
        _HISTORY_CACHE[sid] = (key, messages)


def _history_cache_invalidate(sid: str) -> None:
    with _HISTORY_CACHE_LOCK:
        _HISTORY_CACHE.pop(sid, None)
        _TITLE_CACHE.pop(sid, None)
        _HISTORY_CACHE_GEN[sid] = _HISTORY_CACHE_GEN.get(sid, 0) + 1


def _history_cache_prune(ids: set[str]) -> None:
    with _HISTORY_CACHE_LOCK:
        for sid in list(_HISTORY_CACHE):
            if sid not in ids:
                del _HISTORY_CACHE[sid]
        for sid in list(_TITLE_CACHE):
            if sid not in ids:
                del _TITLE_CACHE[sid]


def session_messages(sid: str, updated, limit: int) -> list[dict]:
    """Latest `limit` messages of a session for the list preview; cached by updated."""
    key = None
    generation = 0
    if isinstance(updated, int) and not isinstance(updated, bool) and updated > 0:
        key = (updated, limit)
        cached, generation = _history_cache_get(sid, key)
        if cached is not None:
            return cached
    try:
        status, response = session_history(sid, limit, latest=True)
        if status != 200 or not isinstance(response, dict):
            return []
        raw = response.get("data")
        messages = chat_turns(raw if isinstance(raw, list) else [])
    except Exception:
        return []
    if key is not None:
        _history_cache_set(sid, key, messages, generation)
    return messages


def session_overview(limit: int = 20, history_limit: int = 0) -> list[dict]:
    """Sessions with derived titles, optionally latest messages, fetched concurrently."""
    sessions = list_sessions(limit)
    ids = {s["id"] for s in sessions if s.get("id")}
    _history_cache_prune(ids)
    if not sessions:
        return sessions
    title_futures = {}
    history_futures = {}
    workers = len(sessions) * (2 if history_limit > 0 else 1)
    with ThreadPoolExecutor(max_workers=min(workers, HISTORY_WORKERS)) as pool:
        for s in sessions:
            sid = s.get("id")
            if not sid:
                continue
            if not s.get("title"):
                title_futures[sid] = pool.submit(_derive_title, sid, s.get("updated"))
            if history_limit > 0:
                history_futures[sid] = pool.submit(
                    session_messages, sid, s.get("updated"), history_limit)
    for s in sessions:
        sid = s.get("id")
        title_future = title_futures.get(sid)
        if title_future is not None:
            s["title"] = title_future.result()
        if history_limit > 0:
            history_future = history_futures.get(sid)
            s["messages"] = history_future.result() if history_future is not None else []
    return sessions


def create_session(title: str, agent: str = "general") -> tuple[int, dict]:
    return _api("POST", "/api/session", body={"title": title, "agent": agent})


def send_sentence(sid: str, text: str) -> tuple[int, dict]:
    return _api("POST", f"/api/session/{sid}/prompt", body={"text": text})


def delete_session(sid: str) -> tuple[int, dict]:
    return _api("DELETE", f"/api/session/{sid}")


def session_history(sid: str, limit: int = 50, latest: bool = False) -> tuple[int, dict | list | str]:
    order = "desc" if latest else "asc"
    status, response = _api("GET", f"/api/session/{sid}/message?order={order}&limit={limit}")
    if latest and isinstance(response, dict) and isinstance(response.get("data"), list):
        response = {**response, "data": list(reversed(response["data"]))}
    return status, response


def wait_for_turn(sid: str) -> tuple[int, dict | list | str]:
    return _api("POST", f"/api/experimental/session/{sid}/wait", timeout=WAIT_TIMEOUT)


def _message_time(msg: dict):
    ts = msg.get("time")
    return ts.get("created") if isinstance(ts, dict) else ts


def turn_answer(raw: list, since: int | None) -> tuple[str, str | None, int | None]:
    """Answer text, failure message and assistant time for the turn starting at `since`."""
    messages = [
        msg for msg in raw
        if isinstance(msg, dict) and (since is None or (_message_time(msg) or 0) >= since)
    ]
    for msg in messages:
        if msg.get("type") == "idle" and msg.get("outcome") not in (None, "succeeded"):
            err = msg.get("error")
            if isinstance(err, dict):
                err = err.get("message") or err.get("type")
            return "", str(err or f"turn {msg.get('outcome')}"), None
    assistant = [msg for msg in messages if msg.get("type") == "assistant"]
    answer = "".join(
        part.get("text") or ""
        for msg in assistant
        for part in (msg.get("content") or [])
        if isinstance(part, dict) and part.get("type") == "text"
    )
    times = [
        t for t in (_message_time(msg) for msg in assistant)
        if isinstance(t, int) and not isinstance(t, bool) and t > 0
    ]
    return answer, None, times[-1] if times else None


def _error_text(response, fallback: str) -> str:
    if isinstance(response, dict):
        err = response.get("error")
        if isinstance(err, dict):
            return str(err.get("message") or err.get("type") or fallback)
        if err:
            return str(err)
        if response.get("message"):
            return str(response["message"])
    elif isinstance(response, str) and response:
        return response
    return fallback


def chat_turns(raw: list) -> list[dict]:
    """User and assistant turns oldest first: role, text, time, assistant agent."""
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
            turn = {"role": "assistant", "text": text, "time": _message_time(msg)}
            agent = msg.get("agent")
            if isinstance(agent, str) and agent.strip():
                turn["agent"] = agent.strip()
            turns.append(turn)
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
    existing = get_channel(sid)
    device = profile["device"] if "device" in profile else existing.get("device")
    feature = profile["feature"] if "feature" in profile else existing.get("feature")
    data = {
        "channel": name,
        "label": preset["label"],
        "inputs": preset["inputs"],
        "outputs": preset["outputs"],
        "rules": preset["rules"],
        "device": device or "",
        "feature": feature or "",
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
    if not isinstance(card, dict) or card.get("closed"):
        return None
    return card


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
            query = parse_qs(path.query)
            try:
                limit = int((query.get("limit") or ["20"])[0])
                history_limit = int((query.get("history") or ["0"])[0])
            except ValueError:
                return self._send(400, {"error": "limit and history must be numbers"})
            if history_limit < 0:
                history_limit = 0
            return self._send(200, {"sessions": session_overview(limit, history_limit)})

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
            status, response = session_history(parts[1], limit, latest=True)
            if status != 200:
                return self._send(status, response)
            raw = response.get("data") if isinstance(response, dict) else []
            return self._send(200, {"messages": chat_turns(raw or [])})

        return self._send(404, {"error": "unknown path"})

    def do_POST(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        data = self._read()

        if parts == ["sessions"]:
            # An empty title lets opencode name the session from the conversation.
            title = (data.get("title") or "").strip()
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
            prompt = f"{card}\n\n{text}" if card else text
            status, response = send_sentence(sid, prompt)
            if status not in (200, 201):
                return self._send(status, {
                    "accepted": False,
                    "error": _error_text(response, "prompt failed"),
                })
            user = response.get("data") if isinstance(response, dict) else None
            if not isinstance(user, dict):
                user = {}
            user_time = _message_time(user)
            user_text = user.get("text")
            if user_text is None:
                user_text = (user.get("payload") or {}).get("text") or prompt
            status, response = wait_for_turn(sid)
            if status not in (200, 204):
                return self._send(status if status >= 400 else 502, {
                    "accepted": False,
                    "error": _error_text(response, "turn timed out or failed"),
                })
            status, response = session_history(sid)
            if status != 200:
                return self._send(status, {
                    "accepted": False,
                    "error": _error_text(response, "history failed"),
                })
            raw = response.get("data") if isinstance(response, dict) else []
            answer, failure, answer_time = turn_answer(raw or [], user_time)
            if failure:
                return self._send(502, {"accepted": False, "error": failure})
            _history_cache_invalidate(sid)
            return self._send(200, {
                "accepted": True,
                "answer": answer,
                "time": answer_time or 0,
                "user": {"text": user_text, "time": user_time},
            })

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "channel":
            return self._send(200, set_channel(parts[1], data))

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "card":
            if not isinstance(data, dict) or not isinstance(data.get("questions"), list):
                return self._send(400, {"error": "card must be an object with a questions list"})
            return self._send(200, set_card(parts[1], data))

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "decision":
            sid = parts[1]
            card = get_card(sid)
            if card is None:
                return self._send(404, {"error": "no card for session"})
            data = data if isinstance(data, dict) else {}
            question_id = data.get("question")
            question = next((
                q for q in card.get("questions") or []
                if isinstance(q, dict) and q.get("id") == question_id
            ), None)
            if question is None:
                return self._send(400, {"error": "unknown question"})
            option_id = data.get("option")
            option = next((
                o for o in question.get("options") or []
                if isinstance(o, dict) and o.get("id") == option_id
            ), None)
            if option is None:
                return self._send(400, {"error": "unknown option"})
            answers = card.get("answers")
            if not isinstance(answers, dict):
                answers = {}
            if question_id in answers:
                if answers[question_id] != option_id:
                    return self._send(409, {"error": "question already answered"})
            else:
                sentence = (f"Decision: {question.get('label') or question_id}: "
                            f"{option.get('label') or option_id}")
                context = context_card(sid)
                prompt = f"{context}\n\n{sentence}" if context else sentence
                status, response = send_sentence(sid, prompt)
                if status not in (200, 201):
                    return self._send(status, {
                        "accepted": False,
                        "error": _error_text(response, "prompt failed"),
                    })
                answers[question_id] = option_id
                card["answers"] = answers
                set_card(sid, card)
            if data.get("end"):
                card["closed"] = True
                set_card(sid, card)
            _history_cache_invalidate(sid)
            return self._send(200, card)

        return self._send(404, {"error": "unknown path"})

    def do_DELETE(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        if len(parts) == 2 and parts[0] == "sessions":
            status, response = delete_session(parts[1])
            _history_cache_invalidate(parts[1])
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
