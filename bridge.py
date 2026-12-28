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
import base64
import contextlib
import gzip
import hashlib
import io
import json
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import uuid
import wave
from concurrent.futures import ThreadPoolExecutor
from email.parser import BytesParser
from html.parser import HTMLParser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer as _ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlencode, urlparse

OPENCODE = os.environ.get("OPENCODE_BIN", "opencode")

# Voice messages: the car records 16 kHz mono signed-16-bit little-endian PCM.
# OpenCode Go transcribes them with an audio-capable chat model; Go has no
# /audio/transcriptions endpoint (that one is Console pay-as-you-go).
AUDIO_RATE = 16000
AUDIO_MAX_BYTES = 16 * 1024 * 1024  # about 8 minutes of PCM, held in memory only
AUDIO_CHUNK_SECONDS = 60            # one Go request per chunk
AUDIO_TIMEOUT = 120
AUDIO_MODEL = "mimo-v2.6-flash"     # catalog: opencode-go/mimo-v2.6-flash
AUDIO_INSTRUCTION = (
    "Transkribiere die Sprachnachricht wortgetreu auf Deutsch. "
    "Gib nur den Text zurück."
)
GO_INFERENCE_URL = "https://opencode.ai/inference/go/openai/v1/chat/completions"
GO_KEY_ENV = "OPENCODE_GO_API_KEY"
GO_AUTH_DB = Path(os.environ.get(
    "OPENCODE_AUTH_DB", Path.home() / ".local/share/opencode/opencode.db"))

# Software-factory worktrees live under this root; sessions run there come from
# `opencode run` with no agent set on the session.
FACTORY_WORKSPACES = os.environ.get("SOFTWARE_FACTORY_WORKSPACES", "/mnt/oc-storage/factory")
TIMEOUT = 30
WAIT_TIMEOUT = 120
HISTORY_WORKERS = 16
# opencode rejects message requests with limit > 200:
# InvalidRequestError "Expected a value less than or equal to 200 at [\"limit\"]".
OPENCODE_MESSAGE_LIMIT_MAX = 200
# Window used for history hashes and after-hash tail detection.
HISTORY_HASH_LIMIT = 100
# Extra raw messages fetched on after-hash requests so the previous fixed
# window can still be matched after new messages pushed it back.
HISTORY_HASH_LOOKBACK = 100
HISTORY_HASH_FETCH = min(HISTORY_HASH_LIMIT + HISTORY_HASH_LOOKBACK, OPENCODE_MESSAGE_LIMIT_MAX)

# Per-session message previews keyed by (session updated, limit). The updated
# timestamp comes from opencode itself, so a new turn makes the key miss.
_HISTORY_CACHE: dict[str, tuple[tuple[int, int], list[dict], bool]] = {}
# Derived titles for blank/generic opencode titles, keyed by session updated.
_TITLE_CACHE: dict[str, tuple[int, str]] = {}
# Title state for blank/generic opencode titles, keyed by session id:
#   pending  opencode title is blank/generic, so a prompt may supply the title
#   settled  title is final (written by the bridge or passed on create)
#   title    title to show from GET /sessions while opencode still reports blank
_TITLE_STATE: dict[str, dict] = {}
# Bumped on every invalidation so an in-flight fetch cannot repopulate a
# preview after a say, decision or delete landed.
_HISTORY_CACHE_GEN: dict[str, int] = {}
_HISTORY_CACHE_LOCK = threading.Lock()
TURN_GRACE = 1.0
WAIT_RETRY = 1.0
PARTIAL_POLL = 0.5
# The opencode model catalog changes rarely; a short cache keeps repeated
# /models and model-switch validation calls off the 0.5 s subprocess path.
MODEL_CACHE_TTL = 60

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
    except FileNotFoundError:
        return 503, {"error": f"opencode command not found: {OPENCODE}"}
    except OSError as exc:
        return 503, {"error": f"opencode is not reachable: {exc}"}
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


def strip_context_card(text: str) -> str:
    """Remove the bridge's internal context card prefix from stored user text."""
    if not isinstance(text, str) or not text.startswith("[context card "):
        return text
    end = text.find("]")
    if end == -1:
        return text
    rest = text[end + 1:]
    if rest.startswith("\n"):
        rest = rest[1:]
        if rest.startswith("\n"):
            rest = rest[1:]
    return rest


def content_title(turns: list[dict]) -> str:
    """First non-empty user line, used when opencode left the session title blank."""
    for turn in turns:
        if turn.get("role") != "user":
            continue
        text = strip_context_card((turn.get("text") or "").strip()).strip()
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


def _needs_title(session: dict) -> bool:
    title = (session.get("title") or "").strip()
    return not title or title.lower() in GENERIC_TITLES


def session_parent_id(session: dict) -> str | None:
    parent = session.get("parentID") or session.get("parent_id")
    if isinstance(parent, str) and parent.strip():
        return parent.strip()
    return None


def session_status(session: dict) -> str:
    """Failed from the idle outcome; running from time.busy/idle; else done.

    `opencode run --standalone` starts its own server process, so its sessions never
    appear in the background service's active map. `time.busy` is the last run start
    and `time.idle` the last idle; busy without a newer idle marks a live run, so the
    list needs no active-map call.
    """
    outcome = session.get("outcome")
    if isinstance(outcome, str):
        outcome = outcome.strip().lower()
        if outcome in ("failed", "interrupted", "error"):
            return "failed"
    ts = session.get("time") or {}
    busy = ts.get("busy")
    idle = ts.get("idle")
    if isinstance(busy, (int, float)) and not isinstance(busy, bool) and busy > 0:
        if (
            not isinstance(idle, (int, float))
            or isinstance(idle, bool)
            or busy > idle
        ):
            return "running"
    return "done"


# opencode returns only the newest 50 sessions by default; fetch all pages so
# children of older runs are still counted and listed in the tree.
SESSION_FETCH_LIMIT = 2000
# The phone lists rows, then asks for the same list with previews. Reuse the
# snapshot from that first request briefly so one refresh pays one list call.
SESSION_SNAPSHOT_TTL = 3.0
_SESSION_SNAPSHOT: tuple[float, list[dict]] | None = None
_SESSION_SNAPSHOT_LOCK = threading.Lock()


def _session_snapshot_get() -> list[dict] | None:
    with _SESSION_SNAPSHOT_LOCK:
        if _SESSION_SNAPSHOT is None:
            return None
        stamped, raw = _SESSION_SNAPSHOT
        if time.monotonic() - stamped > SESSION_SNAPSHOT_TTL:
            return None
        return raw


def _session_snapshot_set(raw: list[dict]) -> None:
    global _SESSION_SNAPSHOT
    with _SESSION_SNAPSHOT_LOCK:
        _SESSION_SNAPSHOT = (time.monotonic(), raw)


def _session_snapshot_clear() -> None:
    global _SESSION_SNAPSHOT
    with _SESSION_SNAPSHOT_LOCK:
        _SESSION_SNAPSHOT = None


def fetch_all_sessions() -> list[dict]:
    """All opencode sessions, following `cursor.next` when the first page is full."""
    raw: list[dict] = []
    seen: set[str] = set()
    cursor = None
    for _ in range(50):
        path = f"/api/session?limit={SESSION_FETCH_LIMIT}"
        if cursor:
            path += f"&cursor={quote(str(cursor), safe='')}"
        status, data = _api("GET", path)
        if status != 200 or not isinstance(data, dict):
            break
        page = data.get("data") or []
        if not isinstance(page, list):
            break
        for s in page:
            if not isinstance(s, dict):
                continue
            sid = s.get("id")
            if isinstance(sid, str):
                if sid in seen:
                    continue
                seen.add(sid)
            raw.append(s)
        if len(page) < SESSION_FETCH_LIMIT:
            break
        cur = data.get("cursor")
        nxt = cur.get("next") if isinstance(cur, dict) else None
        if not nxt or nxt == cursor:
            break
        cursor = nxt
    return raw


def _children_by_parent(raw: list) -> dict[str, list[dict]]:
    children: dict[str, list[dict]] = {}
    for s in raw:
        if not isinstance(s, dict):
            continue
        pid = session_parent_id(s)
        if pid:
            children.setdefault(pid, []).append(s)
    return children


def _session_item(
    session: dict,
    title: str,
    children_by_parent: dict[str, list[dict]],
) -> dict:
    return _default_bridge()._session_item(session, title, children_by_parent)



def list_sessions(limit: int = 20, reuse_snapshot: bool = False) -> list[dict]:
    raw = _session_snapshot_get() if reuse_snapshot else None
    if raw is None:
        raw = fetch_all_sessions()
        if not reuse_snapshot:
            _session_snapshot_set(raw)
    if not raw:
        return []
    by_parent = _children_by_parent(raw)
    _title_state_prune({
        s.get("id") for s in raw if isinstance(s, dict) and s.get("id")
    })
    raw.sort(key=lambda s: (s.get("time") or {}).get("updated") or 0, reverse=True)
    chosen = raw[:limit]
    if chosen:
        with ThreadPoolExecutor(max_workers=min(5, len(chosen))) as pool:
            futures = [
                pool.submit(session_title, s.get("id") or "", s)
                if _needs_title(s) else None
                for s in chosen
            ]
            titles = [
                future.result() if future is not None else (s.get("title") or "").strip()
                for s, future in zip(chosen, futures)
            ]
    else:
        titles = []
    result = []
    for s, title in zip(chosen, titles):
        sid = s.get("id") or ""
        if sid and not _needs_title(s):
            _title_state_forget(sid)
        result.append(_session_item(s, title, by_parent))
    return result


TREE_DEPTH_LIMIT = 1


def _children_of(sid: str) -> list[dict]:
    status, data = _api(
        "GET", f"/api/session?parentID={quote(sid, safe='')}&limit=200")
    if status != 200 or not isinstance(data, dict):
        return []
    items = data.get("data") or []
    if not isinstance(items, list):
        return []
    children = [c for c in items if isinstance(c, dict)]
    children.sort(
        key=lambda s: (s.get("time") or {}).get("updated") or 0,
        reverse=True,
    )
    return children


def session_tree(parts: list[str]):
    """Run tree rows: parent and direct children, without blocking on shell calls."""
    sid = parts[0]
    status, response = _api("GET", f"/api/session/{sid}")
    if status != 200 or not isinstance(response, dict):
        return status, response if isinstance(response, dict) else {
            "error": "session not found"}
    session = response.get("data") if isinstance(response.get("data"), dict) else response
    if not isinstance(session, dict):
        return 404, {"error": "session not found"}
    sid = session.get("id") or sid
    session = {**session, "id": sid}
    children_raw = _children_of(sid) if TREE_DEPTH_LIMIT >= 1 else []
    entries = [session] + children_raw
    with ThreadPoolExecutor(max_workers=min(5, len(entries))) as pool:
        futures = [
            pool.submit(session_title, entry.get("id") or "", entry)
            for entry in entries
        ]
        titles = [future.result() for future in futures]
    parent_item = _session_item(
        session, titles[0], {sid: children_raw})
    children = [
        self._session_item(child, title, {})
        for child, title in zip(children_raw, titles[1:])
    ]
    return 200, {
        "session": parent_item,
        "children": children,
        "depth_limit": TREE_DEPTH_LIMIT,
    }


def _history_cache_get(
    sid: str, updated: int, limit: int,
) -> tuple[list[dict] | None, int]:
    """Cached messages for `updated` when they cover `limit` or the full history."""
    with _HISTORY_CACHE_LOCK:
        generation = _HISTORY_CACHE_GEN.get(sid, 0)
        cached = _HISTORY_CACHE.get(sid)
        if cached is not None and cached[0][0] == updated:
            cached_limit = cached[0][1]
            messages = cached[1]
            complete = bool(cached[2]) if len(cached) > 2 else False
            if cached_limit >= limit or complete or len(messages) >= limit:
                return messages, generation
    return None, generation


def _history_cache_set(
    sid: str,
    key: tuple[int, int],
    messages: list[dict],
    generation: int,
    complete: bool = False,
) -> None:
    with _HISTORY_CACHE_LOCK:
        if _HISTORY_CACHE_GEN.get(sid, 0) != generation:
            return
        cached = _HISTORY_CACHE.get(sid)
        if cached is not None and cached[0][0] > key[0]:
            return
        if cached is not None and cached[0][0] == key[0]:
            old_complete = bool(cached[2]) if len(cached) > 2 else False
            if not complete and (old_complete or len(cached[1]) >= len(messages)):
                return
        _HISTORY_CACHE[sid] = (key, messages, complete)


def _history_cache_invalidate(sid: str) -> None:
    with _HISTORY_CACHE_LOCK:
        _HISTORY_CACHE.pop(sid, None)
        _TITLE_CACHE.pop(sid, None)
        _HISTORY_CACHE_GEN[sid] = _HISTORY_CACHE_GEN.get(sid, 0) + 1
    _session_snapshot_clear()


def _history_cache_prune(ids: set[str]) -> None:
    with _HISTORY_CACHE_LOCK:
        for sid in list(_HISTORY_CACHE):
            if sid not in ids:
                del _HISTORY_CACHE[sid]
        for sid in list(_TITLE_CACHE):
            if sid not in ids:
                del _TITLE_CACHE[sid]


def session_messages(sid: str, updated, limit: int) -> list[dict]:
    """Latest `limit` messages of a session for the list preview; cached by updated.

    The cache holds the whole visible window of the fetch, so a later list
    request with a larger `history` limit reuses it instead of fetching again.
    """
    key = None
    generation = 0
    if isinstance(updated, int) and not isinstance(updated, bool) and updated > 0:
        key = (updated, limit)
        cached, generation = _history_cache_get(sid, updated, limit)
        if cached is not None:
            return cached[-max(1, limit):]
    try:
        status, response, messages, complete = _recent_turns(sid, limit)
        if status != 200:
            return []
    except Exception:
        return []
    if key is not None:
        _history_cache_set(sid, key, messages, generation, complete)
    return messages[-max(1, limit):]


def session_overview(limit: int = 20, history_limit: int = 0) -> list[dict]:
    """Sessions with derived titles, optionally latest messages, fetched concurrently."""
    sessions = list_sessions(limit, reuse_snapshot=history_limit > 0)
    ids = {s["id"] for s in sessions if s.get("id")}
    _history_cache_prune(ids)
    if not sessions:
        return sessions
    history_futures = {}
    if history_limit > 0:
        workers = len(sessions)
        with ThreadPoolExecutor(max_workers=min(workers, HISTORY_WORKERS)) as pool:
            for s in sessions:
                sid = s.get("id")
                if not sid:
                    continue
                history_futures[sid] = pool.submit(
                    session_messages, sid, s.get("updated"), history_limit)
    else:
        # A cold list still needs Lavish URLs from message text; scan the latest
        # window for sessions without a cached preview and remember what it finds.
        pending = [
            s for s in sessions
            if s.get("id") and _cached_session_messages(s["id"], s.get("updated")) is None
        ]
        if pending:
            with ThreadPoolExecutor(max_workers=min(len(pending), HISTORY_WORKERS)) as pool:
                futures = [
                    pool.submit(session_messages, s["id"], s.get("updated"), 1)
                    for s in pending
                ]
                for future in futures:
                    future.result()
    for s in sessions:
        sid = s.get("id")
        if history_limit > 0:
            history_future = history_futures.get(sid)
            s["messages"] = history_future.result() if history_future is not None else []
        messages = s.get("messages") if history_limit > 0 else None
        if messages is None:
            messages = _cached_session_messages(sid, s.get("updated")) if sid else None
        pages = session_pages(sid, messages) if sid else []
        s["page"] = pages[-1]["url"] if pages else None
        s["pages"] = pages
    return sessions


def create_session(title: str, agent: str = "general") -> tuple[int, dict]:
    body = {"title": title, "agent": agent, "location": {"directory": SESSION_DIRECTORY}}
    return _api("POST", "/api/session", body=body)


def send_sentence(sid: str, text: str) -> tuple[int, dict]:
    return _api("POST", f"/api/session/{sid}/prompt", body={"text": text})


def delete_session(sid: str) -> tuple[int, dict]:
    return _api("DELETE", f"/api/session/{sid}")


def _model_list_path(directory: str) -> str:
    query = urlencode({"location[directory]": directory, "types": "chat"})
    return f"/api/model?{query}"


def parse_model(info) -> dict | None:
    """Chat model entry from opencode's Model.Info."""
    if not isinstance(info, dict):
        return None
    mid = info.get("id") or info.get("modelID")
    provider = info.get("providerID")
    if not isinstance(mid, str) or not mid.strip():
        return None
    if not isinstance(provider, str) or not provider.strip():
        return None
    variants: list[str] = []
    raw_variants = info.get("variants")
    if isinstance(raw_variants, list):
        for variant in raw_variants:
            vid = variant.get("id") if isinstance(variant, dict) else variant
            if isinstance(vid, str) and vid and vid not in variants:
                variants.append(vid)
    name = info.get("name")
    model = {
        "id": mid.strip(),
        "providerID": provider.strip(),
        "name": name.strip() if isinstance(name, str) and name.strip() else mid.strip(),
        "variants": variants,
        "enabled": bool(info.get("enabled", True)),
    }
    caps = info.get("capabilities")
    if isinstance(caps, dict):
        model["capabilities"] = {
            "tools": bool(caps.get("tools", False)),
            "input": [i for i in caps.get("input") or [] if isinstance(i, str)],
            "output": [o for o in caps.get("output") or [] if isinstance(o, str)],
            "temperature": bool(caps.get("temperature", False)),
        }
    return model


def parse_model_ref(ref) -> dict | None:
    """Session model reference: id, providerID and optional variant."""
    if not isinstance(ref, dict):
        return None
    mid = ref.get("id")
    provider = ref.get("providerID")
    if not isinstance(mid, str) or not mid.strip():
        return None
    if not isinstance(provider, str) or not provider.strip():
        return None
    variant = ref.get("variant")
    if not isinstance(variant, str) or not variant.strip():
        variant = None
    return {"id": mid.strip(), "providerID": provider.strip(), "variant": variant}


def session_history(sid: str, limit: int = 50, latest: bool = False) -> tuple[int, dict | list | str]:
    order = "desc" if latest else "asc"
    limit = min(limit, OPENCODE_MESSAGE_LIMIT_MAX)
    status, response = _api("GET", f"/api/session/{sid}/message?order={order}&limit={limit}")
    if latest and isinstance(response, dict) and isinstance(response.get("data"), list):
        response = {**response, "data": list(reversed(response["data"]))}
    return status, response


HISTORY_OVERFETCH = 4
HISTORY_RAW_MIN = 20
# opencode rejects message requests with limit > 200.
HISTORY_RAW_MAX = min(OPENCODE_MESSAGE_LIMIT_MAX, 200)


def _recent_turns(sid: str, limit: int = 50):
    """Visible messages of one bounded raw window, oldest first.

    Returns `(status, response, messages, complete)`. `messages` is the whole
    visible window, not cut to `limit`, so callers can cache it and serve a
    later larger limit from the same fetch. `complete` is true when the raw
    window was not truncated, so `messages` is the session's full history.
    """
    wanted = max(1, limit)
    raw_limit = min(max(wanted * HISTORY_OVERFETCH, HISTORY_RAW_MIN), HISTORY_RAW_MAX)
    page_scope = SESSION_PAGES.scope(sid)
    while True:
        status, response = session_history(sid, raw_limit, latest=True)
        if status != 200 or not isinstance(response, dict):
            return status, response, [], False
        raw = response.get("data")
        raw = raw if isinstance(raw, list) else []
        truncated = len(raw) >= raw_limit
        messages = chat_turns(raw)
        # A window cut inside a multi-step answer starts with an incomplete assistant turn.
        if truncated:
            while messages and messages[0].get("role") == "assistant":
                messages.pop(0)
        if len(messages) >= wanted or not truncated or raw_limit >= HISTORY_RAW_MAX:
            page_scope.remember(pages_from_messages(messages))
            return 200, response, messages, not truncated
        raw_limit = min(raw_limit * 2, HISTORY_RAW_MAX)


def recent_messages(sid: str, limit: int = 50) -> tuple[int, dict | list | str]:
    """Latest `limit` visible chat messages, oldest first.

    opencode counts raw history entries, including blank assistant steps and idle
    messages, so fetch a bounded window and grow it only while fewer visible
    messages than requested were found.
    """
    status, response, messages, _ = _recent_turns(sid, limit)
    if status != 200:
        return status, response
    return 200, {"messages": messages[-max(1, limit):]}


def _message_page(sid: str, limit: int, cursor: str | None = None):
    limit = min(max(1, limit), HISTORY_RAW_MAX)
    if cursor:
        path = (f"/api/session/{sid}/message?limit={limit}"
                f"&cursor={quote(cursor, safe='')}")
    else:
        path = f"/api/session/{sid}/message?order=desc&limit={limit}"
    return _api("GET", path)


def history_page(sid: str, limit: int = 50, before: str | None = None):
    """Older page of visible chat turns, following opencode's backward cursor.

    `before` is the opaque cursor from the previous page's `next`; an empty
    value starts at the newest page. Raw pages are consumed whole so `next`
    stays aligned. If a page starts inside a multi-step assistant turn, older
    pages are joined until that turn is whole. Duplicate raw ids across pages
    are dropped so overlapping page boundaries never repeat visible messages.
    """
    wanted = max(1, limit)
    raw_limit = min(max(wanted * HISTORY_OVERFETCH, HISTORY_RAW_MIN), HISTORY_RAW_MAX)
    page_scope = SESSION_PAGES.scope(sid)
    cursor = before or None
    raw: list = []
    seen_ids: set[str] = set()
    next_cursor = None
    turns: list[dict] = []
    while True:
        status, response = _message_page(sid, raw_limit, cursor)
        if status != 200 or not isinstance(response, dict):
            return status, response
        data = response.get("data")
        page = data if isinstance(data, list) else []
        cursor_info = response.get("cursor")
        page_next = cursor_info.get("next") if isinstance(cursor_info, dict) else None
        next_cursor = page_next if isinstance(page_next, str) and page_next else None
        oldest_first = []
        for msg in reversed(page):
            if isinstance(msg, dict):
                mid = msg.get("id")
                if isinstance(mid, str) and mid:
                    if mid in seen_ids:
                        continue
                    seen_ids.add(mid)
            oldest_first.append(msg)
        raw = oldest_first + raw
        turns = chat_turns(raw)
        if not page:
            next_cursor = None
            break
        if not next_cursor:
            break
        if (raw and _is_assistant(raw[0])) or len(turns) < wanted:
            cursor = next_cursor
            continue
        break
    page_scope.remember(pages_from_messages(turns))
    return 200, {"messages": turns, "next": next_cursor,
                 "has_more": next_cursor is not None}


def wait_for_turn(sid: str) -> tuple[int, dict | list | str]:
    return _api("POST", f"/api/experimental/session/{sid}/wait", timeout=WAIT_TIMEOUT)


def _message_time(msg: dict):
    ts = msg.get("time")
    return ts.get("created") if isinstance(ts, dict) else ts


# ------------------------------------------------------------ history window

_HASH_MOD = (1 << 61) - 1
_HASH_BASES = (911382323, 972663749)


def _history_fingerprint(msg) -> str:
    # Include the whole message so in-place updates (text, completed time,
    # streamed steps) change the hash even when id and time.created stay equal.
    return json.dumps(msg, sort_keys=True, ensure_ascii=False, default=str, separators=(",", ":"))


def _history_digest(msg) -> int:
    fingerprint = _history_fingerprint(msg).encode("utf-8")
    return int.from_bytes(hashlib.sha256(fingerprint).digest(), "big") % _HASH_MOD


def _is_assistant(msg) -> bool:
    return isinstance(msg, dict) and msg.get("type") == "assistant"


def _visible_history(raw: list, limit: int, truncated: bool = False) -> list[dict]:
    messages = chat_turns(raw)
    # A window cut inside a multi-step answer starts with an incomplete assistant turn.
    if truncated:
        while messages and messages[0].get("role") == "assistant":
            messages.pop(0)
    if limit <= 0:
        return []
    return messages[-limit:]


class HistoryWindow:
    """Raw history window: rolling hash, sliding boundaries and after-hash tail.

    `raw` is oldest first. The canonical window is the latest
    HISTORY_HASH_LIMIT raw messages; `after` is the hash of an older cached
    window, which may have slid at most HISTORY_HASH_LOOKBACK messages back.
    """

    def __init__(self, raw: list):
        self.raw = raw if isinstance(raw, list) else []
        self.length = len(self.raw)
        digests = [_history_digest(msg) for msg in self.raw]
        self.prefixes = []
        self.powers = []
        for base in _HASH_BASES:
            prefix = [0] * (self.length + 1)
            for index, digest in enumerate(digests):
                prefix[index + 1] = (prefix[index] * base + digest) % _HASH_MOD
            powers = [1] * (self.length + 1)
            for index in range(1, self.length + 1):
                powers[index] = powers[index - 1] * base % _HASH_MOD
            self.prefixes.append(prefix)
            self.powers.append(powers)

    def range_hash(self, start: int, end: int) -> str:
        span = end - start
        parts = []
        for prefix, powers in zip(self.prefixes, self.powers):
            value = (prefix[end] - prefix[start] * powers[span]) % _HASH_MOD
            parts.append(f"{value:016x}")
        return "".join(parts)

    def window_hash(self, limit: int = HISTORY_HASH_LIMIT) -> str:
        return self.range_hash(max(0, self.length - limit), self.length)

    def find_end(self, after: str, truncated: bool = False) -> int | None:
        """Index just past the cached window that matches `after`."""
        max_back = min(self.length - 1, HISTORY_HASH_LOOKBACK)
        for back in range(1, max_back + 1):
            end = self.length - back
            if truncated and end < HISTORY_HASH_LIMIT:
                break
            start = max(0, end - HISTORY_HASH_LIMIT)
            if self.range_hash(start, end) == after:
                return end
        return None

    def delta(self, after: str, limit: int, truncated: bool = False) -> dict:
        """Response document for `/history?after=<hash>`, reset or full tail."""
        current = self.window_hash()
        if after and after == current:
            return {"changed": False, "hash": current, "messages": []}
        end = self.find_end(after, truncated) if after else None
        if end is not None:
            start = end
            # Keep a joined assistant answer whole when the cached hash ends mid-answer.
            if (start < self.length and _is_assistant(self.raw[start])
                    and _is_assistant(self.raw[end - 1])):
                while start > 0 and _is_assistant(self.raw[start - 1]):
                    start -= 1
            # Return the whole tail: cutting it would skip messages between
            # the cached prefix and the limit while advancing the hash.
            tail = chat_turns(self.raw[start:]) if limit > 0 else []
            return {"changed": True, "hash": current, "reset": False, "messages": tail}
        window = _visible_history(self.raw, limit, truncated=truncated)
        return {"changed": True, "hash": current, "reset": True, "messages": window}


def _is_assistant(msg) -> bool:
    return isinstance(msg, dict) and msg.get("type") == "assistant"

def history_window(sid: str, limit: int = HISTORY_HASH_LIMIT):
    page_scope = SESSION_PAGES.scope(sid)
    status, response = session_history(sid, limit, latest=True)
    if status != 200:
        return status, response, None
    raw = response.get("data") if isinstance(response, dict) else []
    raw = raw if isinstance(raw, list) else []
    page_scope.remember(pages_from_messages(chat_turns(raw)))
    return 200, response, raw


def history_hash_document(sid: str) -> tuple[int, dict]:
    status, response, raw = history_window(sid)
    if status != 200:
        return status, response
    return 200, {"hash": HistoryWindow(raw).window_hash()}


def history_delta(sid: str, after: str, limit: int = 50) -> tuple[int, dict]:
    fetch_limit = HISTORY_HASH_FETCH if after else HISTORY_HASH_LIMIT
    status, response, raw = history_window(sid, fetch_limit)
    if status != 200:
        return status, response
    document = HistoryWindow(raw).delta(
        after, limit, truncated=len(raw) >= fetch_limit)
    return 200, document


def _anchored_messages(raw: list, since: int | None = None,
                       user_id: str | None = None) -> list[dict]:
    messages = [msg for msg in raw if isinstance(msg, dict)]
    start = None
    if user_id:
        for index, msg in enumerate(messages):
            if msg.get("id") == user_id:
                start = index
                break
    if start is not None:
        return messages[start:]
    if since is not None:
        return [msg for msg in messages if (_message_time(msg) or 0) >= since]
    last_user = None
    for index, msg in enumerate(messages):
        if msg.get("type") == "user":
            last_user = index
    return messages[last_user:] if last_user is not None else []


def turn_answer(raw: list, since: int | None = None,
                user_id: str | None = None) -> tuple[str, str | None, int | None]:
    """Answer text, failure message and assistant time for one turn.

    Anchored on the returned user message id when present, otherwise on the start
    time, and never on the whole history.
    """
    messages = _anchored_messages(raw, since, user_id)
    for msg in messages:
        if msg.get("type") == "idle" and msg.get("outcome") not in (None, "succeeded"):
            err = msg.get("error")
            if isinstance(err, dict):
                err = err.get("message") or err.get("type")
            return "", str(err or f"turn {msg.get('outcome')}"), None
    assistant = [msg for msg in messages if msg.get("type") == "assistant"]
    answer = "".join(_assistant_text(msg) for msg in assistant)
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


def _assistant_text(msg: dict) -> str:
    return "".join(
        part.get("text") or ""
        for part in (msg.get("content") or [])
        if isinstance(part, dict) and part.get("type") == "text"
    )


_TOOL_LABELS = {
    "shell": "Shell",
    "bash": "Shell",
    "execute": "Execute",
    "read": "Read",
    "edit": "Edit",
    "write": "Write",
    "patch": "Patch",
    "apply_patch": "Patch",
    "grep": "Search",
    "glob": "Search",
    "search": "Search",
    "websearch": "Search",
    "webfetch": "Fetch",
    "list": "List",
    "task": "Task",
    "skill": "Skill",
    "todowrite": "Todo",
    "todoread": "Todo",
}
_TOOL_INPUT_KEYS = {
    "shell": ("command",),
    "bash": ("command",),
    "execute": ("code",),
    "read": ("path", "filePath", "file_path"),
    "edit": ("path", "filePath", "file_path"),
    "write": ("path", "filePath", "file_path"),
    "patch": ("path", "filePath", "file_path"),
    "apply_patch": ("path", "filePath", "file_path"),
    "grep": ("query", "pattern"),
    "glob": ("query", "pattern"),
    "search": ("query", "pattern"),
    "websearch": ("query",),
    "webfetch": ("url",),
    "list": ("path",),
    "task": ("description", "prompt"),
}
_ACTIVITY_MAX_LINES = 3
_ACTIVITY_MAX_LINE = 80
# Fallback string fields that hold tool output or model text, never input.
_ACTIVITY_OUTPUT_KEYS = {
    "output", "content", "result", "error", "errors", "reasoning", "text",
    "stdout", "stderr", "body", "response",
}


def _tool_label(name: str) -> str:
    label = _TOOL_LABELS.get(name.lower())
    if label:
        return label
    words = name.replace("_", " ").replace("-", " ").strip()
    return words.title() if words else name


def _short_activity_input(value) -> str:
    if isinstance(value, str):
        text = value
    elif isinstance(value, dict):
        text = ""
        for key in ("command", "code", "path", "filePath", "file_path",
                    "query", "pattern", "url", "description", "prompt"):
            found = value.get(key)
            if isinstance(found, str) and found.strip():
                text = found
                break
        if not text:
            for key, found in value.items():
                if (isinstance(key, str)
                        and key.lower() not in _ACTIVITY_OUTPUT_KEYS
                        and isinstance(found, str) and found.strip()):
                    text = found
                    break
    else:
        return ""
    text = text.replace("\r\n", "\n").replace("\r", "\n").strip()
    if not text:
        return ""
    raw_lines = text.split("\n")
    lines = []
    for line in raw_lines[:_ACTIVITY_MAX_LINES]:
        line = line.rstrip()
        if len(line) > _ACTIVITY_MAX_LINE:
            line = line[:_ACTIVITY_MAX_LINE - 1].rstrip() + "…"
        lines.append(line)
    if len(raw_lines) > _ACTIVITY_MAX_LINES and lines:
        last = lines[-1]
        lines[-1] = (last[:_ACTIVITY_MAX_LINE - 1].rstrip() + "…"
                     if len(last) >= _ACTIVITY_MAX_LINE else last + "…")
    return "\n".join(lines)


def _activity_from_part(part) -> dict | None:
    if not isinstance(part, dict) or part.get("type") != "tool":
        return None
    name = part.get("name")
    state = part.get("state")
    if not isinstance(name, str) or not name.strip():
        return None
    if not isinstance(state, dict):
        return None
    status = state.get("status")
    if not isinstance(status, str) or not status.strip():
        return None
    name = name.strip()
    value = state.get("input")
    keys = _TOOL_INPUT_KEYS.get(name.lower(), ())
    if isinstance(value, dict) and keys:
        choice = None
        for key in keys:
            found = value.get(key)
            if isinstance(found, str) and found.strip():
                choice = found
                break
        if choice is not None:
            value = choice
    return {
        "tool": name,
        "label": _tool_label(name),
        "status": status.strip(),
        "input": _short_activity_input(value),
    }


def _last_activity(content) -> dict | None:
    activity = None
    if isinstance(content, list):
        for part in content:
            found = _activity_from_part(part)
            if found is not None:
                activity = found
    return activity


def turn_activity(raw: list, since: int | None = None,
                  user_id: str | None = None) -> dict | None:
    activity = None
    for msg in _anchored_messages(raw, since, user_id):
        if msg.get("type") != "assistant":
            continue
        found = _last_activity(msg.get("content"))
        if found is not None:
            activity = found
    return activity


SHELL_LONG_RUNNING_MS = 5_000


def _tool_call_output(state: dict) -> str:
    for key in ("output", "stdout"):
        value = state.get(key)
        if isinstance(value, str) and value:
            return value
    content = state.get("content")
    if isinstance(content, list):
        texts = [
            item.get("text") for item in content
            if isinstance(item, dict) and item.get("type") == "text"
            and isinstance(item.get("text"), str)
        ]
        if texts:
            return "\n".join(texts)
    error = state.get("error")
    if isinstance(error, dict) and isinstance(error.get("message"), str):
        return error["message"]
    if isinstance(error, str):
        return error
    return ""


def session_tool_calls(sid: str, limit: int = OPENCODE_MESSAGE_LIMIT_MAX) -> list[dict]:
    """Long-running or still running shell calls from the history, oldest first."""
    status, response = session_history(sid, limit=limit, latest=True)
    if status != 200 or not isinstance(response, dict):
        return []
    raw = response.get("data")
    raw = raw if isinstance(raw, list) else []
    calls: list[dict] = []
    for msg in raw:
        if not isinstance(msg, dict) or msg.get("type") != "assistant":
            continue
        content = msg.get("content")
        if not isinstance(content, list):
            continue
        turn_time = _message_time(msg)
        for part in content:
            if not isinstance(part, dict) or part.get("type") != "tool":
                continue
            name = part.get("name")
            if not isinstance(name, str) or not name.strip():
                continue
            if name.strip().lower() not in ("shell", "bash"):
                continue
            state = part.get("state")
            if not isinstance(state, dict):
                continue
            status_name = state.get("status")
            if not isinstance(status_name, str) or not status_name.strip():
                continue
            status_name = status_name.strip()
            part_time = part.get("time") if isinstance(part.get("time"), dict) else {}
            ran = part_time.get("ran")
            completed = part_time.get("completed")
            active = status_name.lower() in ("running", "streaming")
            long_running = (
                isinstance(ran, (int, float)) and isinstance(completed, (int, float))
                and completed - ran >= SHELL_LONG_RUNNING_MS
            )
            if not active and not long_running:
                continue
            inp = state.get("input")
            command = ""
            if isinstance(inp, dict):
                raw_cmd = inp.get("command")
                if isinstance(raw_cmd, str):
                    command = raw_cmd
            elif isinstance(inp, str):
                command = inp
            call_id = part.get("id")
            if not isinstance(call_id, str) or not call_id.strip():
                call_id = part.get("callID")
            if not isinstance(call_id, str):
                call_id = ""
            created = part_time.get("created")
            calls.append({
                "id": call_id,
                "tool": name.strip().lower(),
                "command": command,
                "status": status_name,
                "output": _tool_call_output(state),
                "time": created if isinstance(created, (int, float)) else turn_time,
            })
    return calls


def chat_turns(raw: list) -> list[dict]:
    """User and assistant turns oldest first: role, text, time, assistant agent.

    Consecutive assistant messages are steps of one answer and join into one
    turn; steps without answer text (tool/reasoning only) do not create one.
    """
    turns = []
    previous_assistant = False
    pending_activity = None
    for msg in raw:
        if not isinstance(msg, dict):
            continue
        kind = msg.get("type")
        if kind == "user":
            previous_assistant = False
            pending_activity = None
            text = msg.get("text")
            if text is None:
                text = (msg.get("payload") or {}).get("text") or ""
            text = strip_context_card(text)
            turn = {
                "role": "user",
                "text": text,
                "time": _message_time(msg),
            }
            page = message_page(text)
            if page:
                turn["page"] = page
            turns.append(turn)
        elif kind == "assistant":
            activity = _last_activity(msg.get("content"))
            if activity is not None:
                pending_activity = activity
            text = _assistant_text(msg)
            turn_time = _message_time(msg)
            agent = msg.get("agent")
            agent = agent.strip() if isinstance(agent, str) and agent.strip() else None
            if previous_assistant and turns and turns[-1].get("role") == "assistant":
                if text.strip():
                    turns[-1]["text"] += text
                if turn_time is not None:
                    turns[-1]["time"] = turn_time
                if agent:
                    turns[-1]["agent"] = agent
                if pending_activity is not None:
                    turns[-1]["activity"] = pending_activity
                page = message_page(turns[-1]["text"])
                if page:
                    turns[-1]["page"] = page
            elif text.strip():
                turn = {"role": "assistant", "text": text, "time": turn_time}
                if agent:
                    turn["agent"] = agent
                if pending_activity is not None:
                    turn["activity"] = pending_activity
                page = message_page(text)
                if page:
                    turn["page"] = page
                turns.append(turn)
            previous_assistant = True
        else:
            previous_assistant = False
            pending_activity = None
    return turns


# ------------------------------------------------------------ lavish pages

LAVISH_PAGE_RE = re.compile(
    r"https?://[^\s<>()\[\]{}\"'`*_~]*:4387/session/[^\s<>()\[\]{}\"'`*_~]+",
    re.IGNORECASE,
)


def is_lavish_url(url) -> bool:
    """True for an http(s) review URL on the Lavish port with a session key."""
    if not isinstance(url, str) or not url or any(c.isspace() for c in url):
        return False
    try:
        parsed = urlparse(url)
        port = parsed.port
    except ValueError:
        return False
    if parsed.scheme not in ("http", "https") or not parsed.hostname or port != 4387:
        return False
    return re.fullmatch(r"/session/[A-Za-z0-9-]+/?", parsed.path) is not None


def extract_lavish_urls(text) -> list[str]:
    """Lavish review URLs in text, oldest occurrence first, unique."""
    if not isinstance(text, str):
        return []
    urls: list[str] = []
    for match in LAVISH_PAGE_RE.findall(text):
        url = match.rstrip(".,;:!?")
        if not is_lavish_url(url):
            continue
        if url in urls:
            urls.remove(url)
        urls.append(url)
    return urls


def message_page(text) -> str | None:
    urls = extract_lavish_urls(text)
    return urls[-1] if urls else None


def _page_path(sid: str) -> Path:
    return PAGES / f"{_safe_sid(sid)}.json"


def _now_ms() -> int:
    return int(time.time() * 1000)


def _merge_pages(stored, entries) -> list[dict]:
    """Merge stored pages and extracted entries by URL, newest occurrence last."""
    merged: dict[str, dict] = {}
    order = 0
    for page in stored or []:
        url = page.get("url") if isinstance(page, dict) else None
        if not isinstance(url, str) or not url:
            continue
        updated = page.get("updated")
        if not isinstance(updated, int) or isinstance(updated, bool):
            updated = 0
        title = page.get("title") if isinstance(page.get("title"), str) else ""
        merged[url] = {"url": url, "title": title, "updated": updated, "_order": order}
        order += 1
    for entry in entries or []:
        if not isinstance(entry, dict):
            continue
        url = entry.get("url")
        if not isinstance(url, str) or not url:
            continue
        updated = entry.get("updated")
        if not isinstance(updated, int) or isinstance(updated, bool):
            updated = 0
        previous = merged.get(url)
        if previous is not None:
            title = previous["title"]
            if updated < previous["updated"]:
                continue
        else:
            title = entry.get("title") if isinstance(entry.get("title"), str) else ""
        merged.pop(url, None)
        merged[url] = {"url": url, "title": title, "updated": updated, "_order": order}
        order += 1
    pages = sorted(merged.values(), key=lambda p: (p["updated"], p["_order"]))
    return [
        {"url": p["url"], "title": p["title"], "updated": p["updated"]}
        for p in pages
    ]


class _PageScope:
    def __init__(self, pages: "SessionPages", sid: str, generation: int):
        self._pages = pages
        self._sid = sid
        self._generation = generation

    def remember(self, entries) -> None:
        self._pages._remember(self._sid, entries, self._generation)

    def remember_urls(self, urls: list[str], timestamp=None) -> None:
        if not urls:
            return
        updated = timestamp if isinstance(timestamp, int) and not isinstance(timestamp, bool) else _now_ms()
        self.remember([{"url": url, "updated": updated} for url in urls])


class SessionPages:
    """Owns page files, the delete generation and the page lock.

    Callers capture a scope before a long operation and remember through it;
    a delete invalidates scopes so an in-flight operation cannot recreate the
    file after the session is gone.
    """

    def __init__(self):
        self._lock = threading.Lock()
        self._generations: dict[str, int] = {}

    def _generation(self, sid: str) -> int:
        with self._lock:
            return self._generations.get(sid, 0)

    def scope(self, sid: str) -> _PageScope:
        return _PageScope(self, sid, self._generation(sid))

    def pages(self, sid: str) -> list[dict]:
        with _session_lock(sid, "page"):
            return self._read(sid)

    def _read(self, sid: str) -> list[dict]:
        path = _page_path(sid)
        if not path.exists():
            return []
        try:
            data = json.loads(path.read_text())
        except (OSError, json.JSONDecodeError):
            return []
        if not isinstance(data, list):
            return []
        return [p for p in data if isinstance(p, dict) and isinstance(p.get("url"), str)]

    def add(self, sid: str, url: str, title: str | None = None) -> tuple[dict, list[dict]]:
        url = url.strip()
        with _session_lock(sid, "page"):
            pages = self._read(sid)
            existing = next((p for p in pages if p.get("url") == url), None)
            if title is None:
                title = existing.get("title", "") if existing else ""
            pages = [p for p in pages if p.get("url") != url]
            entry = {"url": url, "title": title, "updated": _now_ms()}
            pages.append(entry)
            _atomic_write(_page_path(sid), json.dumps(pages, ensure_ascii=False, indent=2))
        return entry, pages

    def remember(self, sid: str, entries) -> None:
        """Remember entries now; in-flight callers should capture scope() first."""
        self.scope(sid).remember(entries)

    def delete(self, sid: str) -> None:
        """Remove a session's page file and invalidate in-flight scopes."""
        with _session_lock(sid, "page"):
            with self._lock:
                self._generations[sid] = self._generations.get(sid, 0) + 1
            try:
                _page_path(sid).unlink(missing_ok=True)
            except OSError:
                pass

    def _remember(self, sid: str, entries, generation: int) -> None:
        if not entries:
            return
        with _session_lock(sid, "page"):
            with self._lock:
                if self._generations.get(sid, 0) != generation:
                    return
            stored = self._read(sid)
            pages = _merge_pages(stored, entries)
            if pages != stored:
                _atomic_write(_page_path(sid), json.dumps(pages, ensure_ascii=False, indent=2))


SESSION_PAGES = SessionPages()


def get_pages(sid: str) -> list[dict]:
    return SESSION_PAGES.pages(sid)


def add_page(sid: str, url: str, title: str | None = None) -> tuple[dict, list[dict]]:
    return SESSION_PAGES.add(sid, url, title)


def remember_page_entries(sid: str, entries) -> None:
    """Keep Lavish URLs found in messages without overwriting stored titles."""
    SESSION_PAGES.scope(sid).remember(entries)


def remember_pages(sid: str, urls: list[str], timestamp=None) -> None:
    SESSION_PAGES.scope(sid).remember_urls(urls, timestamp)


def pages_from_messages(messages) -> list[dict]:
    entries: list[dict] = []
    for msg in messages or []:
        if not isinstance(msg, dict):
            continue
        text = msg.get("text") or ""
        urls = extract_lavish_urls(text)
        if not urls:
            continue
        ts = msg.get("time")
        if not isinstance(ts, int) or isinstance(ts, bool):
            ts = 0
        for url in urls:
            entries = [entry for entry in entries if entry["url"] != url]
            entries.append({"url": url, "title": "", "updated": ts})
    return entries


# ------------------------------------------------------------ car pages

# Limits for the car host: ListTemplate defaults to six rows (content_limit_list)
# and two lines each for a row title and its secondary text. The bridge owns
# these limits and delivers the final, host-safe rows; the car module only lays
# them out. Rows the car appends itself are reserved here first: up to two
# offline status rows and one interaction-error row. Microphone/input rows are
# planned into the same budget before page content is pruned.
CAR_PAGE_MAX_ROWS = 6
CAR_PAGE_STATUS_RESERVE = 2
CAR_PAGE_ERROR_RESERVE = 1
CAR_PAGE_CAR_RESERVE = 3
CAR_PAGE_MAX_OPTIONS = 4
CAR_PAGE_TITLE_MAX = 64
CAR_PAGE_TEXT_MAX = 240
CAR_PAGE_ROW_TITLE_MAX = 80
CAR_PAGE_ROW_TEXT_MAX = 120
CAR_PAGE_BUTTON_MAX = 40
CAR_PAGE_PHONE_HINT = "Full page on the phone"
CAR_PAGE_SPEAK_TITLE = "Speak answer"
CAR_PAGE_MORE_TITLE = "More on the phone"
CAR_PAGE_MORE_INPUTS_TITLE = "More fields on the phone"
CAR_PAGE_HTML_LIMIT = 1_000_000
LAVISH_HTTP_TIMEOUT = 4.0

_HTML_VOID = {
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link",
    "meta", "param", "source", "track", "wbr",
}
_HTML_SKIP = {"head", "script", "style", "noscript", "template"}
_HTML_UNSUPPORTED = {
    "table", "svg", "canvas", "video", "audio", "iframe", "object", "embed",
    "select", "dialog", "pre",
}
_HTML_CONTROL = {"input", "textarea", "button", "select"}
_HTML_HEADINGS = {"h1": 1, "h2": 2, "h3": 3, "h4": 4, "h5": 5, "h6": 6}
_HTML_BLOCK = {
    "address", "article", "aside", "body", "dd", "details", "div", "dl", "dt",
    "fieldset", "figcaption", "figure", "footer", "form", "header", "hgroup",
    "html", "li", "main", "nav", "ol", "p", "section", "summary", "ul",
}
_HTML_INPUT_TYPES = {
    "text", "search", "email", "tel", "url", "number", "password", "textarea",
}
_HTML_PAGE_TAGS = {
    "a", "abbr", "b", "bdi", "bdo", "br", "cite", "code", "data", "del", "dfn",
    "em", "i", "ins", "kbd", "mark", "q", "s", "samp", "small", "span",
    "strong", "sub", "sup", "time", "u", "var", "wbr",
}


class _HtmlNode:
    __slots__ = ("tag", "attrs", "children", "parent")

    def __init__(self, tag: str, attrs=None, parent=None):
        self.tag = tag
        self.attrs = attrs or {}
        self.children: list = []
        self.parent = parent


class _HtmlTree(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.root = _HtmlNode("document")
        self.stack = [self.root]

    def handle_starttag(self, tag, attrs):
        tag = tag.lower()
        attr_map = {}
        for name, value in attrs:
            name = (name or "").lower()
            if name and name not in attr_map:
                attr_map[name] = value if value is not None else ""
        node = _HtmlNode(tag, attr_map, self.stack[-1])
        self.stack[-1].children.append(node)
        if tag not in _HTML_VOID:
            self.stack.append(node)

    def handle_startendtag(self, tag, attrs):
        tag = tag.lower()
        attr_map = {}
        for name, value in attrs:
            name = (name or "").lower()
            if name and name not in attr_map:
                attr_map[name] = value if value is not None else ""
        node = _HtmlNode(tag, attr_map, self.stack[-1])
        self.stack[-1].children.append(node)

    def handle_endtag(self, tag):
        tag = tag.lower()
        for index in range(len(self.stack) - 1, 0, -1):
            if self.stack[index].tag == tag:
                del self.stack[index:]
                return

    def handle_data(self, data):
        if data:
            self.stack[-1].children.append(data)


def _clean_text(value) -> str:
    if not isinstance(value, str):
        return ""
    return re.sub(r"\s+", " ", value).strip()


def _short_text(value, limit: int) -> str:
    text = _clean_text(value)
    if limit <= 0 or len(text) <= limit:
        return text
    return text[: max(0, limit - 1)].rstrip() + "…"


def _car_page_display_row(title, text="", action="", element="",
                          option="", enabled=True, image="", mic=False):
    """One final row as the car ListTemplate renders it (already within limits)."""
    title = _short_text(title, CAR_PAGE_ROW_TITLE_MAX)
    detail = _short_text(text, CAR_PAGE_ROW_TEXT_MAX)
    if not title:
        title = detail or "…"
        detail = ""
    row = {"title": title}
    if detail:
        row["text"] = detail
    if action:
        row["action"] = action
    if element:
        row["element"] = element
    if option:
        row["option"] = option
    if not enabled:
        row["enabled"] = False
    if image:
        row["image"] = image
    if mic:
        row["mic"] = True
    return row


def _car_page_text_rows(text):
    """Split clean prose into rows of a 80-char title and optional 120-char text."""
    remaining = _clean_text(text)
    rows = []
    while remaining:
        title = _short_text(remaining, CAR_PAGE_ROW_TITLE_MAX)
        if len(remaining) > CAR_PAGE_ROW_TITLE_MAX:
            rest = remaining[CAR_PAGE_ROW_TITLE_MAX - 1:]
            detail = _short_text(rest, CAR_PAGE_ROW_TEXT_MAX)
            consumed = CAR_PAGE_ROW_TEXT_MAX - 1 if len(rest) > CAR_PAGE_ROW_TEXT_MAX else len(rest)
            remaining = rest[consumed:].lstrip()
        else:
            detail = ""
            remaining = ""
        rows.append(_car_page_display_row(title, detail))
    return rows


def _car_page_input_label(block):
    return _clean_text(block.get("label")) or _clean_text(block.get("id")) or "Field"


def _car_page_input_value(block):
    value = _clean_text(block.get("value"))
    return value or _clean_text(block.get("placeholder"))


def _car_page_input_rows(inputs, input_budget, phone_hint):
    """Rows for the microphone/input area within [input_budget], plus optional summary."""
    if not inputs:
        return [], None
    if len(inputs) == 1:
        block = inputs[0]
        label = _clean_text(block.get("label"))
        value = _car_page_input_value(block)
        detail = ": ".join(part for part in (label, value) if part)
        row = _car_page_display_row(
            CAR_PAGE_SPEAK_TITLE, detail, action="speak",
            element=_clean_text(block.get("id")), mic=True,
        )
        return [row], None

    def input_row(block):
        return _car_page_display_row(
            _car_page_input_label(block), _car_page_input_value(block),
            action="input", element=_clean_text(block.get("id")),
        )

    if len(inputs) <= input_budget:
        rows = [input_row(block) for block in inputs]
        if rows:
            rows[-1]["mic"] = True
        return rows, None

    if input_budget <= 1:
        block = inputs[0]
        detail = _car_page_input_value(block)
        omitted = len(inputs) - 1
        detail = " · ".join(part for part in (detail, f"{omitted} more fields") if part)
        row = _car_page_display_row(
            _car_page_input_label(block), detail, action="input",
            element=_clean_text(block.get("id")), mic=True,
        )
        return [row], None

    shown = max(1, input_budget - 1)
    omitted = len(inputs) - shown
    rows = [input_row(block) for block in inputs[:shown]]
    if rows:
        rows[-1]["mic"] = True
    hint = _clean_text(phone_hint) or CAR_PAGE_PHONE_HINT
    summary = _car_page_display_row(
        CAR_PAGE_MORE_INPUTS_TITLE,
        f"{omitted} more fields · {hint}",
        action="input",
        element=_clean_text(inputs[shown].get("id")),
    )
    return rows, summary


def _car_page_rows(page):
    """Final, host-safe display rows for a CarPage dict, within the ListTemplate budget."""
    blocks = [block for block in (page.get("blocks") or []) if isinstance(block, dict)]
    content_rows = []
    text_run = []

    def flush_text_run():
        if not text_run:
            return
        combined = _clean_text(" ".join(text_run))
        text_run.clear()
        if combined:
            content_rows.extend(_car_page_text_rows(combined))

    for block in blocks:
        kind = block.get("type")
        if kind != "text":
            flush_text_run()
        if kind == "text":
            text = _clean_text(block.get("text"))
            if text:
                text_run.append(text)
        elif kind == "rows":
            label = _clean_text(block.get("label"))
            if label:
                content_rows.append(_car_page_display_row(label))
            for item in block.get("items") or []:
                if not isinstance(item, dict):
                    continue
                title = _clean_text(item.get("title"))
                if title:
                    content_rows.append(_car_page_display_row(title, item.get("text", "")))
        elif kind == "radio":
            options = [option for option in (block.get("options") or [])
                       if isinstance(option, dict)]
            if options:
                for option in options:
                    label = _clean_text(option.get("label")) or _clean_text(option.get("id"))
                    parts = []
                    option_text = _clean_text(option.get("text"))
                    if option_text:
                        parts.append(option_text)
                    if option.get("selected"):
                        parts.append("Selected")
                    content_rows.append(_car_page_display_row(
                        label, " · ".join(parts), action="select",
                        element=_clean_text(block.get("id")),
                        option=_clean_text(option.get("id")),
                    ))
            else:
                label = _clean_text(block.get("label"))
                if label:
                    content_rows.append(_car_page_display_row(label))
        elif kind == "buttons":
            for button in block.get("items") or []:
                if not isinstance(button, dict):
                    continue
                content_rows.append(_car_page_display_row(
                    _clean_text(button.get("label")) or "Button",
                    action="button",
                    element=_clean_text(button.get("id")),
                    enabled=button.get("enabled") is not False,
                ))
        elif kind == "image":
            content_rows.append(_car_page_display_row(
                _clean_text(block.get("alt")) or "Image",
                image=_clean_text(block.get("url")),
            ))
    flush_text_run()

    inputs = [block for block in blocks if block.get("type") == "input"]
    fallback = _clean_text(page.get("fallback"))
    phone_hint = _clean_text(page.get("phone_hint")) or CAR_PAGE_PHONE_HINT
    budget = max(1, CAR_PAGE_MAX_ROWS - CAR_PAGE_CAR_RESERVE)
    has_content = bool(content_rows) or bool(fallback)
    if len(inputs) <= 1:
        input_budget = len(inputs)
    elif has_content:
        input_budget = max(1, min(2, budget - 1))
    else:
        input_budget = budget
    input_rows, input_summary = _car_page_input_rows(inputs, input_budget, phone_hint)
    fixed = len(input_rows) + (1 if input_summary else 0)
    available = max(0, budget - fixed)
    hint_needed = bool(fallback) or len(content_rows) > available
    content_limit = available - 1 if hint_needed and available >= 1 else available
    rows = list(content_rows[:content_limit])
    if hint_needed and available >= 1:
        rows.append(_car_page_display_row(fallback or CAR_PAGE_MORE_TITLE, phone_hint))
    if input_summary:
        rows.append(input_summary)
    rows.extend(input_rows)
    return rows


def _iter_nodes(node):
    for child in node.children:
        if isinstance(child, _HtmlNode):
            yield child
            yield from _iter_nodes(child)


def _raw_text(node) -> str:
    parts: list[str] = []

    def walk(current):
        if isinstance(current, str):
            parts.append(current)
            return
        if current.tag in _HTML_SKIP:
            return
        for child in current.children:
            walk(child)

    walk(node)
    return _clean_text(" ".join(parts))


def _label_text(node) -> str:
    parts: list[str] = []

    def walk(current, root=False):
        if isinstance(current, str):
            parts.append(current)
            return
        if not root and (current.tag in _HTML_SKIP or current.tag in _HTML_CONTROL):
            return
        for child in current.children:
            walk(child)

    walk(node, root=True)
    return _clean_text(" ".join(parts))


def _contains_control(node) -> bool:
    if not isinstance(node, _HtmlNode):
        return False
    if node.tag in ("input", "textarea", "button", "select"):
        return True
    return any(_contains_control(child) for child in node.children
               if isinstance(child, _HtmlNode))


def _find_ancestor(node, tag: str):
    current = node.parent
    while current is not None:
        if current.tag == tag:
            return current
        current = current.parent
    return None


def _label_for_node(node, label_for: dict[str, str]) -> str:
    ancestor = _find_ancestor(node, "label")
    if ancestor is not None:
        text = _label_text(ancestor)
        if text:
            return text
    node_id = _clean_text(node.attrs.get("id", ""))
    if node_id and node_id in label_for:
        return label_for[node_id]
    for key in ("aria-label", "title", "placeholder"):
        text = _clean_text(node.attrs.get(key, ""))
        if text:
            return text
    return ""


def _legend_for(node) -> str:
    ancestor = _find_ancestor(node, "fieldset")
    if ancestor is None:
        return ""
    for child in ancestor.children:
        if isinstance(child, _HtmlNode) and child.tag == "legend":
            return _short_text(_label_text(child), CAR_PAGE_TITLE_MAX)
    return ""


def _first_heading(node) -> str:
    if not isinstance(node, _HtmlNode):
        return ""
    if node.tag in _HTML_HEADINGS:
        text = _short_text(_raw_text(node), CAR_PAGE_TITLE_MAX)
        if text:
            return text
    for child in node.children:
        if isinstance(child, _HtmlNode):
            text = _first_heading(child)
            if text:
                return text
    return ""


def _last_heading(node) -> str:
    if not isinstance(node, _HtmlNode):
        return ""
    for child in reversed(node.children):
        if isinstance(child, _HtmlNode):
            text = _last_heading(child)
            if text:
                return text
    if node.tag in _HTML_HEADINGS:
        return _short_text(_raw_text(node), CAR_PAGE_TITLE_MAX)
    return ""


def _preceding_heading(node) -> str:
    current = node
    while isinstance(current, _HtmlNode) and current.parent is not None:
        parent = current.parent
        try:
            index = parent.children.index(current)
        except ValueError:
            index = 0
        for sibling in reversed(parent.children[:index]):
            if isinstance(sibling, _HtmlNode):
                text = _last_heading(sibling)
                if text:
                    return text
        current = parent
    return ""


def _control_context(node) -> str:
    """Question/fieldset context for a repeated control such as a note field."""
    form = _find_ancestor(node, "form")
    legend = _legend_for(node)
    heading = ""
    if form is not None:
        heading = _first_heading(form)
        if not heading:
            heading = _short_text(
                form.attrs.get("aria-label", "") or form.attrs.get("title", ""),
                CAR_PAGE_TITLE_MAX,
            )
    if not heading and not legend:
        heading = _preceding_heading(form if form is not None else node)
    if not heading and not legend and form is not None:
        heading = _short_text(
            form.attrs.get("data-lavish-question", ""), CAR_PAGE_TITLE_MAX)
    parts: list[str] = []
    for part in (heading, legend):
        if part and part not in parts:
            parts.append(part)
    return _short_text(" · ".join(parts), CAR_PAGE_TITLE_MAX)


def _css_attr(value: str) -> str:
    return value.replace("\\", "\\\\").replace('"', '\\"')


def _css_id(value: str) -> str:
    if re.fullmatch(r"[A-Za-z_][A-Za-z0-9_-]*", value):
        return f"#{value}"
    return f'[id="{_css_attr(value)}"]'


def _attr_selector(node) -> str:
    parts = [node.tag]
    for key in ("name", "type", "value"):
        value = node.attrs.get(key, "")
        value = value.strip() if isinstance(value, str) else ""
        if value:
            parts.append(f'[{key}="{_css_attr(value)}"]')
    return "".join(parts)


def lavish_html_to_car_page(html: str, url: str = "", title: str = "") -> dict:
    """Conservative Lavish HTML -> CarPage model for Android Auto templates."""
    raw_html = html if isinstance(html, str) else ""
    parser = _HtmlTree()
    try:
        parser.feed(raw_html[: CAR_PAGE_HTML_LIMIT + 1])
        parser.close()
    except Exception:
        # A malformed Lavish artifact still yields whatever parsed before the error.
        pass
    root = parser.root

    document_title = ""
    for node in _iter_nodes(root):
        if node.tag == "title":
            document_title = _short_text(_raw_text(node), CAR_PAGE_TITLE_MAX)
            break

    id_counts: dict[str, int] = {}
    question_counts: dict[str, int] = {}
    for node in _iter_nodes(root):
        node_id = node.attrs.get("id", "").strip()
        if node_id:
            id_counts[node_id] = id_counts.get(node_id, 0) + 1
        if node.tag == "form":
            question = node.attrs.get("data-lavish-question", "").strip()
            if question:
                question_counts[question] = question_counts.get(question, 0) + 1

    def selector_for(node) -> str:
        """A CSS selector only when it identifies this one element in the artifact."""
        node_id = node.attrs.get("id", "").strip()
        if node_id and id_counts.get(node_id) == 1:
            return _css_id(node_id)
        form = _find_ancestor(node, "form")
        prefix = ""
        scope = root
        if form is not None:
            form_id = form.attrs.get("id", "").strip()
            question = form.attrs.get("data-lavish-question", "").strip()
            if form_id and id_counts.get(form_id) == 1:
                prefix = f"form{_css_id(form_id)}"
                scope = form
            elif question and question_counts.get(question) == 1:
                prefix = f'form[data-lavish-question="{_css_attr(question)}"]'
                scope = form
        keys = []
        for key in ("name", "type", "value"):
            value = node.attrs.get(key, "")
            value = value.strip() if isinstance(value, str) else ""
            if value:
                keys.append((key, value))
        matches = 0
        for candidate in _iter_nodes(scope):
            if candidate.tag != node.tag:
                continue
            if all(candidate.attrs.get(key, "").strip() == value
                   for key, value in keys):
                matches += 1
        if matches != 1:
            return ""
        child = _attr_selector(node)
        return f"{prefix} {child}" if prefix else child

    label_for: dict[str, str] = {}
    for node in _iter_nodes(root):
        if node.tag != "label":
            continue
        target = _clean_text(node.attrs.get("for", ""))
        if target and target not in label_for:
            label_for[target] = _label_text(node)

    first_heading = ""
    for node in _iter_nodes(root):
        if node.tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
            first_heading = _short_text(_raw_text(node), CAR_PAGE_TITLE_MAX)
            if first_heading:
                break

    blocks: list[dict] = []
    unsupported: list[str] = []
    radio_blocks: dict[str, dict] = {}
    counters = {"text": 0, "rows": 0, "radio": 0, "buttons": 0, "input": 0, "image": 0}
    text_buffer: list[str] = []
    used_ids: set[str] = set()

    def unique_id(preferred: str, prefix: str) -> str:
        base = re.sub(r"[^A-Za-z0-9_-]+", "-", preferred.strip()).strip("-")
        if not base:
            counters[prefix] = counters.get(prefix, 0) + 1
            base = f"{prefix}-{counters[prefix]}"
        candidate = base
        suffix = 2
        while candidate in used_ids:
            candidate = f"{base}-{suffix}"
            suffix += 1
        used_ids.add(candidate)
        return candidate

    def note_unsupported(tag: str):
        if tag not in unsupported:
            unsupported.append(tag)

    def flush_text():
        if not text_buffer:
            return
        raw = _clean_text(" ".join(text_buffer))
        text_buffer.clear()
        if not raw:
            return
        if len(raw) > CAR_PAGE_TEXT_MAX:
            note_unsupported("more text")
        blocks.append({
            "type": "text",
            "id": unique_id("", "text"),
            "text": _short_text(raw, CAR_PAGE_TEXT_MAX),
        })

    def add_buttons(label: str, element_id: str, enabled: bool = True,
                    context: str = "", selector: str = ""):
        label = _short_text(label, CAR_PAGE_BUTTON_MAX) or "Button"
        button = {"id": element_id, "label": label, "enabled": bool(enabled)}
        if context:
            button["context"] = context
        if selector:
            button["selector"] = selector
        if blocks and blocks[-1].get("type") == "buttons":
            buttons = blocks[-1]["items"]
            if len(buttons) < CAR_PAGE_MAX_OPTIONS:
                buttons.append(button)
            else:
                note_unsupported("more buttons")
            return
        blocks.append({"type": "buttons", "items": [button]})

    group_ids: dict[str, str] = {}

    def add_radio(node):
        name = _clean_text(node.attrs.get("name", "")) or "choice"
        value = _clean_text(node.attrs.get("value", "")) or name
        if name not in group_ids:
            group_ids[name] = unique_id(name, "radio")
        group_id = group_ids[name]
        context = _control_context(node)
        legend = _legend_for(node)
        label = _label_for_node(node, label_for) or legend or value
        if group_id not in radio_blocks:
            group = {
                "type": "radio",
                "id": group_id,
                "label": _short_text(legend or context or name, CAR_PAGE_TITLE_MAX),
                "options": [],
            }
            if context:
                group["context"] = context
            radio_blocks[group_id] = group
            blocks.append(group)
        options = radio_blocks[group_id]["options"]
        option_id = value
        if any(option["id"] == option_id for option in options):
            option_id = unique_id(f"{group_id}-{value}", "option")
        if len(options) < CAR_PAGE_MAX_OPTIONS:
            option = {
                "id": option_id,
                "label": _short_text(label, CAR_PAGE_TITLE_MAX),
                "selected": "checked" in node.attrs,
            }
            selector = selector_for(node)
            if selector:
                option["selector"] = selector
            options.append(option)
        else:
            note_unsupported("more radio options")

    def add_text_input(node):
        tag = node.tag
        kind = "textarea" if tag == "textarea" else _clean_text(
            node.attrs.get("type", "text") or "text").lower()
        if tag == "input" and kind not in _HTML_INPUT_TYPES:
            if kind not in ("checkbox", "radio", "submit", "button", "reset", "image"):
                unsupported.append(f"input:{kind}")
            return
        preferred = _clean_text(node.attrs.get("id", "")) or _clean_text(
            node.attrs.get("name", ""))
        element_id = unique_id(preferred, "input")
        label = _label_for_node(node, label_for) or preferred or element_id
        if tag == "textarea":
            value = _raw_text(node)
        else:
            value = _clean_text(node.attrs.get("value", ""))
        context = _control_context(node)
        selector = selector_for(node)
        counters["input"] += 1
        block = {
            "type": "input",
            "id": element_id,
            "label": _short_text(label, CAR_PAGE_TITLE_MAX),
            "value": value,
            "placeholder": _short_text(node.attrs.get("placeholder", ""), CAR_PAGE_TITLE_MAX),
            "multiline": tag == "textarea",
        }
        if context:
            block["context"] = context
        if selector:
            block["selector"] = selector
        blocks.append(block)

    def add_button(node):
        tag = node.tag
        if tag == "input":
            button_type = _clean_text(node.attrs.get("type", "")).lower()
            if button_type not in ("submit", "button", "reset", "image"):
                return
            label = (_clean_text(node.attrs.get("value", ""))
                     or _clean_text(node.attrs.get("aria-label", ""))
                     or _clean_text(node.attrs.get("title", ""))
                     or "Button")
        else:
            label = (_label_text(node)
                     or _clean_text(node.attrs.get("aria-label", ""))
                     or _clean_text(node.attrs.get("title", ""))
                     or "Button")
        preferred = _clean_text(node.attrs.get("id", ""))
        element_id = unique_id(preferred, "button")
        add_buttons(label, element_id, "disabled" not in node.attrs,
                    _control_context(node), selector_for(node))

    def walk(node):
        if isinstance(node, str):
            text_buffer.append(node)
            return
        tag = node.tag
        if tag in ("document", "html", "body", "main"):
            for child in node.children:
                walk(child)
            return
        if tag in _HTML_SKIP:
            return
        if tag in _HTML_HEADINGS:
            flush_text()
            raw = _raw_text(node)
            short = _short_text(raw, CAR_PAGE_TEXT_MAX)
            if short:
                if len(raw) > CAR_PAGE_TEXT_MAX:
                    note_unsupported("more text")
                blocks.append({
                    "type": "text",
                    "id": unique_id("", "text"),
                    "text": short,
                    "heading": _HTML_HEADINGS[tag],
                })
            return
        if tag == "label" and _contains_control(node):
            controls = [child for child in node.children
                        if isinstance(child, _HtmlNode) and child.tag in _HTML_CONTROL]
            if not controls:
                controls = list(_iter_nodes(node))
                controls = [child for child in controls if child.tag in _HTML_CONTROL]
            for child in controls:
                handle_control(child, label_override=_label_text(node))
            return
        if tag == "label" and _clean_text(node.attrs.get("for", "")):
            # A label for a separate input only names that input; its text is
            # not a paragraph of its own.
            return
        if tag in _HTML_CONTROL:
            handle_control(node)
            return
        if tag in ("ul", "ol"):
            flush_text()
            items = []
            for child in node.children:
                if not isinstance(child, _HtmlNode) or child.tag != "li":
                    continue
                text = _short_text(_label_text(child), CAR_PAGE_ROW_TEXT_MAX)
                if not text:
                    text = _short_text(_clean_text(child.attrs.get("value", "")),
                                       CAR_PAGE_ROW_TEXT_MAX)
                if text:
                    counters["rows"] += 1
                    items.append({
                        "id": unique_id(_clean_text(child.attrs.get("id", "")), "row"),
                        "title": _short_text(text, CAR_PAGE_ROW_TITLE_MAX),
                    })
                # Nested interactive content still becomes supported blocks.
                for nested in _iter_nodes(child):
                    if nested.tag in _HTML_CONTROL or nested.tag in _HTML_UNSUPPORTED:
                        walk(nested)
            if items:
                counters["rows"] += 1
                if len(items) > CAR_PAGE_MAX_ROWS:
                    note_unsupported("more list items")
                blocks.append({
                    "type": "rows",
                    "id": f"rows-{counters['rows']}",
                    "label": "",
                    "items": items[:CAR_PAGE_MAX_ROWS],
                })
            return
        if tag in _HTML_UNSUPPORTED:
            flush_text()
            note_unsupported(tag)
            return
        if tag == "img":
            flush_text()
            src = _clean_text(node.attrs.get("src", "") or node.attrs.get("data-src", ""))
            alt = _short_text(node.attrs.get("alt", ""), CAR_PAGE_ROW_TITLE_MAX)
            if src and (src.startswith("http://") or src.startswith("https://")):
                counters["image"] += 1
                blocks.append({
                    "type": "image",
                    "id": unique_id(_clean_text(node.attrs.get("id", "")), "image"),
                    "url": src,
                    "alt": alt or "Image",
                })
            else:
                note_unsupported("img")
            return
        if tag in _HTML_BLOCK:
            flush_text()
            for child in node.children:
                walk(child)
            flush_text()
            return
        # Inline wrappers: buffer their text but still traverse nested controls.
        for child in node.children:
            walk(child)

    def handle_control(node, label_override: str | None = None):
        tag = node.tag
        if tag == "input":
            kind = _clean_text(node.attrs.get("type", "text") or "text").lower()
            if kind == "radio":
                flush_text()
                add_radio(node)
                return
            if kind == "checkbox":
                flush_text()
                note_unsupported("checkbox")
                return
            if kind in ("submit", "button", "reset", "image"):
                flush_text()
                add_button(node)
                return
            if kind == "hidden":
                return
            flush_text()
            if label_override:
                # Pass the wrapping label through a temporary placeholder attribute.
                node.attrs.setdefault("aria-label", label_override)
            add_text_input(node)
            return
        if tag == "textarea":
            flush_text()
            if label_override:
                node.attrs.setdefault("aria-label", label_override)
            add_text_input(node)
            return
        if tag == "button":
            flush_text()
            add_button(node)
            return
        if tag == "select":
            flush_text()
            note_unsupported("select")
            return

    for child in root.children:
        walk(child)
    flush_text()

    # Radios added into an existing block may sit non-consecutively in source;
    # keep them at their first occurrence without duplicates.
    seen_blocks: set[int] = set()
    ordered_blocks: list[dict] = []
    for block in blocks:
        if id(block) in seen_blocks:
            continue
        seen_blocks.add(id(block))
        ordered_blocks.append(block)

    fallback = ""
    if unsupported:
        names = ", ".join(unsupported[:5])
        if len(unsupported) > 5:
            names += ", …"
        fallback = _short_text(f"Not shown here: {names}.", CAR_PAGE_TEXT_MAX)

    page_title = (_short_text(title, CAR_PAGE_TITLE_MAX)
                  or document_title or first_heading or "Lavish page")
    page = {
        "url": url,
        "title": page_title,
        "blocks": ordered_blocks,
        "fallback": fallback,
        "phone_hint": CAR_PAGE_PHONE_HINT,
    }
    page["rows"] = _car_page_rows(page)
    return page


def _lavish_key(url: str) -> str:
    path = urlparse(url).path.rstrip("/")
    return path.rsplit("/", 1)[-1] if "/session/" in path + "/" else ""


def _lavish_artifact_from_state(key: str, url: str) -> str | None:
    state_file = Path(os.environ.get(
        "LAVISH_STATE_FILE",
        "/mnt/oc-storage/lavish/state/state.json",
    ))
    try:
        data = json.loads(state_file.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    sessions = data.get("sessions") if isinstance(data, dict) else None
    if not isinstance(sessions, dict):
        return None
    entry = sessions.get(key)
    if not isinstance(entry, dict):
        entry = next((
            item for item in sessions.values()
            if isinstance(item, dict)
            and (item.get("key") == key or item.get("url") == url)
        ), None)
    if not isinstance(entry, dict):
        return None
    file_value = entry.get("file")
    if not isinstance(file_value, str) or not file_value:
        return None
    try:
        path = Path(file_value)
        if not path.is_file() or path.stat().st_size > CAR_PAGE_HTML_LIMIT:
            return None
        return path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return None


def fetch_lavish_html(url: str, timeout: float = LAVISH_HTTP_TIMEOUT) -> str:
    """Read a Lavish artifact's HTML from local state or the Lavish server."""
    if not is_lavish_url(url):
        raise ValueError("not a Lavish review URL")
    key = _lavish_key(url)
    local = _lavish_artifact_from_state(key, url)
    if local:
        return local
    request = urllib.request.Request(url, headers={"Accept": "text/html"})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read(CAR_PAGE_HTML_LIMIT + 1)
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        raise RuntimeError(f"Lavish page unreachable: {exc}") from exc
    if len(raw) > CAR_PAGE_HTML_LIMIT:
        raw = raw[:CAR_PAGE_HTML_LIMIT]
    html = raw.decode("utf-8", errors="replace")
    # The session URL wraps the artifact in Lavish chrome; the iframe names the
    # artifact entry, whose load token is printed in the chrome script.
    match = re.search(r'<iframe[^>]+data-artifact-src="([^"]+)"', html)
    if match:
        path = match.group(1)
        token_match = re.search(r'"initialArtifactLoadToken"\s*:\s*"([^"]*)"', html)
        revision_match = re.search(r'"initialArtifactRevision"\s*:\s*(\d+)', html)
        query = ""
        if token_match:
            query = "?" + urlencode({
                "artifact_load_token": token_match.group(1),
                "artifact_revision": revision_match.group(1) if revision_match else "1",
            })
        artifact_url = urlparse(url)._replace(path=path, query=query.lstrip("?"), fragment="").geturl()
        try:
            with urllib.request.urlopen(
                urllib.request.Request(artifact_url, headers={"Accept": "text/html"}),
                timeout=timeout,
            ) as response:
                artifact_raw = response.read(CAR_PAGE_HTML_LIMIT + 1)
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            raise RuntimeError(f"Lavish artifact fetch failed: {exc}") from exc
        candidate = artifact_raw[:CAR_PAGE_HTML_LIMIT].decode("utf-8", errors="replace")
        if "Artifact load expired" in candidate:
            raise RuntimeError("Lavish artifact load expired")
        if not candidate.strip():
            raise RuntimeError("Lavish artifact was empty")
        return candidate
    return html


def post_lavish_prompt(url: str, text: str, element: str = "",
                       label: str = "", timeout: float = LAVISH_HTTP_TIMEOUT,
                       selector: str | None = None) -> dict:
    """Queue a car interaction as a Lavish annotation prompt for the agent."""
    key = _lavish_key(url)
    if not key:
        raise ValueError("not a Lavish review URL")
    parsed = urlparse(url)
    base = f"{parsed.scheme}://{parsed.netloc}"
    payload_prompt = {
        "uid": uuid.uuid4().hex,
        "prompt": text,
        "tag": "car-interaction",
        "text": _short_text(text, CAR_PAGE_TEXT_MAX),
    }
    if element:
        target_selector = f"#{element}" if selector is None else selector.strip()
        if target_selector:
            payload_prompt["selector"] = target_selector
        payload_prompt["target"] = {
            "type": "element",
            "label": _short_text(label or element, CAR_PAGE_ROW_TEXT_MAX),
            "excerpt": _short_text(text, CAR_PAGE_TEXT_MAX),
        }
    body = json.dumps({"prompts": [payload_prompt]}).encode("utf-8")
    request = urllib.request.Request(
        f"{base}/api/{key}/prompts",
        data=body,
        method="POST",
        headers={"Content-Type": "application/json", "Origin": base},
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read(100_000)
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        raise RuntimeError(f"Lavish prompt failed: {exc}") from exc
    try:
        result = json.loads(raw.decode("utf-8") or "{}")
    except (ValueError, UnicodeDecodeError):
        result = {}
    return result if isinstance(result, dict) else {}


def _with_context(context, label) -> str:
    context = _clean_text(context)
    label = _clean_text(label)
    if not context:
        return _short_text(label, CAR_PAGE_TEXT_MAX)
    if not label:
        return _short_text(context, CAR_PAGE_TEXT_MAX)
    if context == label or context in label:
        return _short_text(label, CAR_PAGE_TEXT_MAX)
    if label in context:
        return _short_text(context, CAR_PAGE_TEXT_MAX)
    return _short_text(f"{context}: {label}", CAR_PAGE_TEXT_MAX)


def _car_page_selector(page: dict, element: str, action: str,
                       value: str = "") -> str:
    """The real DOM selector stored for the interacted element, or empty."""
    for block in page.get("blocks") or []:
        if not isinstance(block, dict):
            continue
        kind = block.get("type")
        if kind == "radio" and block.get("id") == element:
            option = next((item for item in block.get("options") or []
                           if item.get("id") == value or item.get("label") == value),
                          None)
            if isinstance(option, dict):
                return str(option.get("selector") or "")
        if kind == "input" and block.get("id") == element:
            return str(block.get("selector") or "")
        if kind == "buttons":
            button = next((item for item in block.get("items") or []
                           if item.get("id") == element), None)
            if isinstance(button, dict):
                return str(button.get("selector") or "")
        if kind == "rows":
            row = next((item for item in block.get("items") or []
                        if item.get("id") == element), None)
            if isinstance(row, dict):
                return str(row.get("selector") or "")
        if kind == "image" and block.get("id") == element:
            return str(block.get("selector") or "")
    return ""


def _car_page_apply_form(page: dict, data: dict) -> None:
    """Overlay the car's local input values and radio selections on a fresh page."""
    inputs = data.get("inputs") if isinstance(data, dict) else None
    radios = data.get("radios") if isinstance(data, dict) else None
    if inputs is not None:
        if not isinstance(inputs, dict) or not all(
                isinstance(key, str) and isinstance(value, str)
                for key, value in inputs.items()):
            raise ValueError("inputs must be an object of strings")
    if radios is not None:
        if not isinstance(radios, dict) or not all(
                isinstance(key, str) and isinstance(value, str)
                for key, value in radios.items()):
            raise ValueError("radios must be an object of strings")
    for block in page.get("blocks") or []:
        if not isinstance(block, dict):
            continue
        kind = block.get("type")
        block_id = block.get("id")
        if kind == "input" and inputs and block_id in inputs:
            block["value"] = inputs[block_id]
        elif kind == "radio" and radios and block_id in radios:
            choice = radios[block_id]
            options = [option for option in block.get("options") or []
                       if isinstance(option, dict)]
            if any(option.get("id") == choice for option in options):
                for option in options:
                    option["selected"] = option.get("id") == choice


def _car_page_finish(updated: dict, prompt: str, label: str):
    updated["rows"] = _car_page_rows(updated)
    return updated, prompt, label


def apply_car_page_interaction(page: dict, element: str, action: str,
                               value: str = "") -> tuple[dict, str, str]:
    """Validate one car interaction against the model and return (page, prompt, label)."""
    element = _clean_text(element)
    action = _clean_text(action).lower() or "tap"
    if action not in ("tap", "button", "select", "input", "submit"):
        raise ValueError("action must be tap, button, select or input")
    if not element:
        raise ValueError("element is missing")
    value = value if isinstance(value, str) else ""
    # Copy only what changes so callers can update their screen immediately.
    updated = json.loads(json.dumps(page))
    for block in updated.get("blocks") or []:
        if not isinstance(block, dict):
            continue
        kind = block.get("type")
        block_context = block.get("context", "")
        if kind == "radio" and block.get("id") == element:
            option = next((item for item in block.get("options") or []
                           if item.get("id") == value or item.get("label") == value), None)
            if option is None:
                raise ValueError("unknown radio option")
            for item in block.get("options") or []:
                item["selected"] = item is option
            label = _with_context(
                block_context, _clean_text(block.get("label") or element))
            choice = _clean_text(option.get("label") or option.get("id") or value)
            return _car_page_finish(updated, f"Lavish page: {label} = {choice}", label)
        if kind == "input" and block.get("id") == element:
            block["value"] = value
            label = _with_context(
                block_context, _clean_text(block.get("label") or element))
            prompt = f"Lavish page: {label} = {value.strip()}"
            return _car_page_finish(updated, prompt, label)
        if kind == "buttons":
            button = next((item for item in block.get("items") or []
                           if item.get("id") == element), None)
            if button is not None:
                if button.get("enabled") is False:
                    raise ValueError("button is disabled")
                base_label = _clean_text(button.get("label") or element)
                context = _clean_text(button.get("context") or block_context)
                label = _with_context(context, base_label)
                if context and context not in base_label:
                    prompt = f"Lavish page: {context}: pressed {base_label}"
                else:
                    prompt = f"Lavish page: pressed {base_label}"
                return _car_page_finish(updated, prompt, label)
        if kind == "rows":
            row = next((item for item in block.get("items") or []
                        if item.get("id") == element), None)
            if row is not None:
                label = _with_context(
                    block_context, _clean_text(row.get("title") or element))
                return _car_page_finish(updated, f"Lavish page: selected {label}", label)
    raise ValueError("unknown element")


def _safe_sid(sid: str) -> str:
    return "".join(c for c in sid if c.isalnum() or c in "_-")


def _atomic_write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=str(path.parent), prefix=f".{path.name}.", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(text)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def _session_lock(sid: str, kind: str):
    return _default_bridge()._session_lock(sid, kind)


class Bridge:
    """The bridge's state and use cases in one object.

    Paths, caches and locks live here, and the state directory is injected:
    a test builds ``Bridge(tmp_path)`` and calls the use cases directly, with
    no server, threads or module reload. Module-level names stay bound to a
    default instance so the script keeps working.
    """

    def __init__(self, state: "Path | str | None" = None):
        raw = "" if state is None else str(state).strip()
        if not raw:
            raw = os.environ.get("AGENT_EVERYWHERE_STATE", "").strip()
        self.state = Path(raw) if raw else Path.home() / ".local/share/agent-everywhere"
        self.meta_dir = self.state / "meta"
        self.cards_dir = self.state / "cards"
        self.turns_dir = self.state / "turns"
        self.pages_dir = self.state / "pages"
        self.session_directory = (
            os.environ.get("AGENT_EVERYWHERE_SESSION_DIRECTORY", "").strip()
            or "/home/pi/code"
        )
        self.TURN_GRACE = TURN_GRACE
        self.WAIT_RETRY = WAIT_RETRY
        self.PARTIAL_POLL = PARTIAL_POLL
        self._HISTORY_CACHE: dict = {}
        self._TITLE_CACHE: dict = {}
        self._TITLE_STATE: dict = {}
        self._HISTORY_CACHE_GEN: dict = {}
        self._HISTORY_CACHE_LOCK = threading.Lock()
        self._PAGE_GEN: dict = {}
        self._MODEL_CACHE: dict = {}
        self._MODEL_CACHE_LOCK = threading.Lock()
        self._LOCKS_GUARD = threading.Lock()
        self._SESSION_LOCKS: dict = {}
        self._TURN_LOCK = threading.Lock()
        self._ACTIVE_LOCK = threading.Lock()
        self._ACTIVE_TURNS: set = set()
        self._SESSION_SNAPSHOT = None
        self._SESSION_SNAPSHOT_SET = False
        self._GO_KEY: str | None = None

    def __getattr__(self, name):
        """Pure helpers and constants still live at module level."""
        try:
            return globals()[name]
        except KeyError:
            raise AttributeError(name) from None

    # -- use cases: HTTP routes map onto these -------------------------------
    def health(self) -> tuple[int, dict]:
        return 200, {"ok": True, "state": str(self.state), "channels": list(CHANNELS)}

    def turn_response(self, turn: dict) -> tuple[int, dict]:
        state = turn.get("state")
        user = turn.get("user") if isinstance(turn.get("user"), dict) else {}
        user_text = user.get("text") or ""
        user_body = {"text": user_text, "time": user.get("time")}
        user_page = user.get("page") or message_page(user_text)
        if user_page:
            user_body["page"] = user_page
        if state == "done":
            answer = turn.get("answer") or ""
            body = {
                "accepted": True,
                "answer": answer,
                "time": turn.get("time") or 0,
                "user": user_body,
            }
            page = message_page(answer)
            if page:
                body["page"] = page
            return 200, body
        if state == "failed":
            return 502, {"accepted": False, "error": turn.get("error") or "turn failed"}
        partial = turn.get("partial") or ""
        body = {
            "accepted": True,
            "pending": True,
            "turn": turn.get("id"),
            "partial": partial,
            "user": user_body,
        }
        activity = turn.get("activity")
        if activity:
            body["activity"] = activity
        page = message_page(partial)
        if page:
            body["page"] = page
        return 202, body

    def turn(self, sid: str, wanted: str | None) -> tuple[int, dict]:
        turn = self.get_turn(sid)
        if turn is None or (wanted and turn.get("id") != wanted):
            return 404, {"error": "no turn for session"}
        if turn.get("state") == "pending":
            self.start_turn_monitor(sid, turn)
        return self.turn_response(turn)

    def history_window_hash(self, raw) -> str:
        return HistoryWindow(raw if isinstance(raw, list) else []).window_hash()

    def history_hash_route(self, sid: str) -> tuple[int, dict]:
        status, response, raw = self.history_window(sid)
        if status != 200:
            return status, response
        return 200, {"hash": self.history_window_hash(raw)}

    def history_delta(self, sid: str, after: str, limit: int) -> tuple[int, dict]:
        fetch_limit = HISTORY_HASH_FETCH if after else HISTORY_HASH_LIMIT
        status, response, raw = self.history_window(sid, fetch_limit)
        if status != 200:
            return status, response
        document = HistoryWindow(raw).delta(
            after, limit, truncated=len(raw) >= fetch_limit)
        return 200, document

    def create(self, data: dict) -> tuple[int, dict]:
        # An empty title lets opencode name the session from the conversation.
        title = (data.get("title") or "").strip()
        status, response = self.create_session(title, data.get("agent") or "general")
        if status == 200 and isinstance(response, dict):
            new = (response.get("data") or {}).get("id")
            if new:
                normalized = _stored_title({"title": title})
                self._title_state_set(
                    new, normalized, pending=not normalized, settled=bool(normalized))
                if data.get("channel"):
                    self.set_channel(
                        new, {"channel": data["channel"], "device": data.get("device")})
            return 200, {"id": new}
        return status, response

    def _begin_turn(self, sid: str):
        """Take the session turn lock, or return (None, (status, body))."""
        turn_lock = self._session_lock(sid, "turn")
        if not turn_lock.acquire(blocking=False):
            return None, (409, {
                "accepted": False,
                "error": "a turn is already running in this session",
            })
        pending = self.get_turn(sid)
        if pending and pending.get("state") == "pending":
            turn_lock.release()
            return None, (409, {
                "accepted": False,
                "error": "a turn is already running in this session",
            })
        return turn_lock, None

    def _say_locked(self, sid: str, text: str) -> tuple[int, dict]:
        """Post a sentence as a turn; the caller holds the session turn lock."""
        page_generation = self._page_generation(sid)
        card = self.context_card(sid)
        prompt = f"{card}\n\n{text}" if card else text
        status, response = send_sentence(sid, prompt)
        if status not in (200, 201):
            return status, {
                "accepted": False,
                "error": _error_text(response, "prompt failed"),
            }
        user = response.get("data") if isinstance(response, dict) else None
        if not isinstance(user, dict):
            user = {}
        user_time = _message_time(user)
        user_id = user.get("id") if isinstance(user.get("id"), str) else None
        user_text = user.get("text")
        if user_text is None:
            user_text = (user.get("payload") or {}).get("text") or prompt
        self._history_cache_invalidate(sid)
        self._write_title_from_history(sid)
        user_body = {
            "text": strip_context_card(user_text),
            "time": user_time,
        }
        user_page = message_page(user_body["text"])
        if user_page:
            user_body["page"] = user_page
        self.remember_pages(sid, extract_lavish_urls(user_body["text"]), user_time,
                           page_generation)
        turn = {
            "id": uuid.uuid4().hex,
            "state": "pending",
            "created": int(time.time()),
            "user": user_body,
            "user_id": user_id,
        }
        self.set_turn(sid, turn)
        done = threading.Event()
        self.start_turn_monitor(sid, turn, done, page_generation)
        done.wait(self.TURN_GRACE)
        current = self.get_turn(sid)
        return self.turn_response(
            current if current and current.get("id") == turn["id"] else turn)

    def say(self, sid: str, data: dict) -> tuple[int, dict]:
        text = (data.get("text") or "").strip()
        if not text:
            return 400, {"error": "text missing"}
        turn_lock, error = self._begin_turn(sid)
        if error is not None:
            return error
        try:
            return self._say_locked(sid, text)
        finally:
            turn_lock.release()

    def audio(self, sid: str, body: bytes, content_type: str) -> tuple[int, dict]:
        turn_lock, error = self._begin_turn(sid)
        if error is not None:
            return error
        try:
            try:
                pcm = self.audio_pcm(body, content_type)
            except ValueError as exc:
                return 400, {"error": str(exc)}
            if not pcm:
                return 400, {"error": "audio body is empty"}
            status, transcript = self.transcribe_pcm(pcm, sid)
            if status != 200:
                return status, {
                    "accepted": False,
                    "error": f"transcription failed: {transcript}",
                }
            return self._say_locked(sid, transcript)
        finally:
            turn_lock.release()

    def pages(self, sid: str, data: dict) -> tuple[int, dict]:
        url = data.get("url")
        if not isinstance(url, str) or not is_lavish_url(url.strip()):
            return 400, {"error": "url must be an http(s) Lavish review URL on port 4387"}
        title = data.get("title")
        if title is not None and not isinstance(title, str):
            return 400, {"error": "title must be a string"}
        entry, pages = self.add_page(sid, url.strip(), title)
        return 200, {"page": entry["url"], "pages": pages}

    def card(self, sid: str, data: dict) -> tuple[int, dict]:
        if not isinstance(data, dict) or not isinstance(data.get("questions"), list):
            return 400, {"error": "card must be an object with a questions list"}
        with self._session_lock(sid, "card"):
            card = self.set_card(sid, data)
        return 200, card

    def decision(self, sid: str, data: dict) -> tuple[int, dict]:
        posted = False
        with self._session_lock(sid, "card"):
            card = self.get_card(sid)
            if card is None:
                return 404, {"error": "no card for session"}
            data = data if isinstance(data, dict) else {}
            question_id = data.get("question")
            question = next((
                q for q in card.get("questions") or []
                if isinstance(q, dict) and q.get("id") == question_id
            ), None)
            if question is None:
                return 400, {"error": "unknown question"}
            option_id = data.get("option")
            option = next((
                o for o in question.get("options") or []
                if isinstance(o, dict) and o.get("id") == option_id
            ), None)
            if option is None:
                return 400, {"error": "unknown option"}
            answers = card.get("answers")
            if not isinstance(answers, dict):
                answers = {}
            if question_id in answers:
                if answers[question_id] != option_id:
                    return 409, {"error": "question already answered"}
            else:
                turn_lock = self._session_lock(sid, "turn")
                if not turn_lock.acquire(blocking=False):
                    return 409, {
                        "accepted": False,
                        "error": "a turn is already running in this session",
                    }
                try:
                    pending = self.get_turn(sid)
                    if pending and pending.get("state") == "pending":
                        return 409, {
                            "accepted": False,
                            "error": "a turn is already running in this session",
                        }
                    sentence = (f"Decision: {question.get('label') or question_id}: "
                                f"{option.get('label') or option_id}")
                    context = self.context_card(sid)
                    prompt = f"{context}\n\n{sentence}" if context else sentence
                    status, response = send_sentence(sid, prompt)
                    if status not in (200, 201):
                        return status, {
                            "accepted": False,
                            "error": _error_text(response, "prompt failed"),
                        }
                    answers[question_id] = option_id
                    card["answers"] = answers
                    self.set_card(sid, card)
                    posted = True
                finally:
                    turn_lock.release()
            if data.get("end"):
                card["closed"] = True
                self.set_card(sid, card)
            self._history_cache_invalidate(sid)
        if posted:
            self._write_title_from_history(sid)
        return 200, card

    def delete(self, sid: str) -> tuple[int, dict]:
        status, response = delete_session(sid)
        self._history_cache_invalidate(sid)
        self._title_state_forget(sid)
        for path in (self._meta_path(sid), self._card_path(sid), self._turn_path(sid)):
            try:
                path.unlink(missing_ok=True)
            except OSError:
                pass
        self._delete_pages(sid)
        return (200 if status < 400 else status), {"deleted": status < 400}

    def car_page(self, sid: str, url: str | None,
                 data: dict | None = None) -> tuple[int, dict]:
        try:
            page = self.car_page_for_session(sid, url, data)
        except ValueError as exc:
            return 400, {"error": str(exc)}
        except LookupError as exc:
            return 404, {"error": str(exc)}
        except RuntimeError as exc:
            return 502, {"error": str(exc)}
        return 200, page

    def interact(self, sid: str, data: dict) -> tuple[int, dict]:
        try:
            page = self.interact_with_car_page(sid, data)
        except ValueError as exc:
            return 400, {"error": str(exc)}
        except LookupError as exc:
            return 404, {"error": str(exc)}
        except RuntimeError as exc:
            return 502, {"error": str(exc)}
        return 200, page

    # -- state helpers -------------------------------------------------------
    def session_kind(self, sid: str, session: dict) -> str:
        """Icon kind for the session list and chat header.

        An open decision card makes it "decision". Sessions in the software-factory
        workspace are "factory" (their `opencode run` sessions have no agent). Otherwise
        the opencode agent name is used when it is one of the four kinds; unknown or
        missing names fall back to "general".
        """
        if self.get_card(sid) is not None:
            return "decision"
        if _in_factory_workspace(session):
            return "factory"
        agent = session.get("agent")
        if isinstance(agent, str):
            agent = agent.strip().lower()
            if agent in SESSION_KINDS:
                return agent
        return "general"

    def _derive_title(self, sid: str, updated) -> str:
        """Title from the first user line, cached by the session's updated timestamp."""
        key = None
        generation = 0
        if isinstance(updated, int) and not isinstance(updated, bool) and updated > 0:
            key = updated
            with self._HISTORY_CACHE_LOCK:
                generation = self._HISTORY_CACHE_GEN.get(sid, 0)
                cached = self._TITLE_CACHE.get(sid)
                if cached is not None and cached[0] == key:
                    return cached[1]
        status, response = self.session_history(sid, limit=5)
        if status != 200 or not isinstance(response, dict):
            return ""
        raw = response.get("data")
        title = content_title(chat_turns(raw if isinstance(raw, list) else []))
        if key is not None:
            with self._HISTORY_CACHE_LOCK:
                if self._HISTORY_CACHE_GEN.get(sid, 0) == generation:
                    cached = self._TITLE_CACHE.get(sid)
                    if cached is None or cached[0] <= key:
                        self._TITLE_CACHE[sid] = (key, title)
        return title

    def _title_state_forget(self, sid: str) -> None:
        with self._HISTORY_CACHE_LOCK:
            self._TITLE_STATE.pop(sid, None)

    def _title_state_prune(self, ids: set[str]) -> None:
        with self._HISTORY_CACHE_LOCK:
            for sid in list(self._TITLE_STATE):
                if sid not in ids:
                    del self._TITLE_STATE[sid]

    def _title_state_set(self, sid: str, title: str = "",
                         pending: bool = False, settled: bool = False) -> None:
        with self._HISTORY_CACHE_LOCK:
            self._TITLE_STATE[sid] = {
                "pending": pending,
                "settled": settled,
                "title": title,
            }

    def _title_pending(self, sid: str) -> bool:
        with self._HISTORY_CACHE_LOCK:
            state = self._TITLE_STATE.get(sid) or {}
            return bool(state.get("pending")) and not state.get("settled")

    def _write_title(self, sid: str, title: str) -> bool:
        """Write a derived title back to opencode once, if it is not set yet."""
        if not sid or not title:
            return False
        with self._session_lock(sid, "title"):
            with self._HISTORY_CACHE_LOCK:
                state = self._TITLE_STATE.get(sid) or {}
                if state.get("settled"):
                    return False
            try:
                status, response = self._api("GET", f"/api/session/{sid}")
            except Exception:
                return False
            session = response.get("data") if status == 200 and isinstance(response, dict) else None
            if not isinstance(session, dict):
                return False
            existing = _stored_title(session)
            if existing:
                self._title_state_set(sid, existing, settled=True)
                return False
            try:
                status, _ = self._api("PATCH", f"/api/session/{sid}", body={"title": title})
            except Exception:
                return False
            if status not in (200, 201, 204):
                return False
            self._title_state_set(sid, title, settled=True)
            return True

    def _derive_and_write_title(self, sid: str, updated) -> str:
        title = self._derive_title(sid, updated)
        if title:
            self._write_title(sid, title)
        return title

    def _write_title_from_history(self, sid: str) -> bool:
        """Write the first user line back after a prompt on a blank-title session."""
        if not self._title_pending(sid):
            return False
        title = self._derive_title(sid, None)
        if not title:
            return False
        return self._write_title(sid, title)

    def session_title(self, sid: str, session: dict) -> str:
        title = _stored_title(session)
        if title:
            if sid:
                self._title_state_forget(sid)
            return title
        if not sid:
            return ""
        with self._HISTORY_CACHE_LOCK:
            state = self._TITLE_STATE.get(sid) or {}
            fallback = state.get("title") or ""
            if not fallback and not state.get("settled"):
                self._TITLE_STATE[sid] = {
                    "pending": True,
                    "settled": False,
                    "title": state.get("title") or "",
                }
        if fallback:
            return fallback
        return self._derive_and_write_title(sid, (session.get("time") or {}).get("updated"))

    def _fetch_all_sessions(self) -> list[dict]:
        raw: list[dict] = []
        seen: set[str] = set()
        cursor = None
        for _ in range(50):
            path = f"/api/session?limit={SESSION_FETCH_LIMIT}"
            if cursor:
                path += f"&cursor={quote(str(cursor), safe='')}"
            status, data = self._api("GET", path)
            if status != 200 or not isinstance(data, dict):
                break
            page = data.get("data") or []
            if not isinstance(page, list):
                break
            for item in page:
                if not isinstance(item, dict):
                    continue
                sid = item.get("id")
                if isinstance(sid, str):
                    if sid in seen:
                        continue
                    seen.add(sid)
                raw.append(item)
            if len(page) < SESSION_FETCH_LIMIT:
                break
            cur = data.get("cursor")
            nxt = cur.get("next") if isinstance(cur, dict) else None
            if not nxt or nxt == cursor:
                break
            cursor = nxt
        return raw

    def list_sessions(self, limit: int = 20, reuse_snapshot: bool = False) -> list[dict]:
        raw = self._SESSION_SNAPSHOT if (reuse_snapshot and self._SESSION_SNAPSHOT_SET) else None
        if raw is None:
            raw = self._fetch_all_sessions()
            if not reuse_snapshot:
                self._SESSION_SNAPSHOT = raw
                self._SESSION_SNAPSHOT_SET = True
        if not raw:
            return []
        by_parent = _children_by_parent(raw)
        self._title_state_prune({
            s.get("id") for s in raw if isinstance(s, dict) and s.get("id")
        })
        raw.sort(key=lambda s: (s.get("time") or {}).get("updated") or 0, reverse=True)
        chosen = raw[:limit]
        if chosen:
            with ThreadPoolExecutor(max_workers=min(5, len(chosen))) as pool:
                futures = [
                    pool.submit(self.session_title, s.get("id") or "", s)
                    if _needs_title(s) else None
                    for s in chosen
                ]
                titles = [
                    future.result() if future is not None else (s.get("title") or "").strip()
                    for s, future in zip(chosen, futures)
                ]
        else:
            titles = []
        result = []
        for s, title in zip(chosen, titles):
            sid = s.get("id") or ""
            if sid and not _needs_title(s):
                self._title_state_forget(sid)
            result.append(self._session_item(s, title, by_parent))
        return result

    def _session_item(
        self,
        session: dict,
        title: str,
        children_by_parent: dict[str, list[dict]],
    ) -> dict:
        ts = session.get("time") or {}
        sid = session.get("id") or ""
        kids = children_by_parent.get(sid, []) if sid else []
        return {
            "id": session.get("id"),
            "title": title,
            "agent": session.get("agent"),
            "kind": self.session_kind(sid, session),
            "updated": ts.get("updated"),
            "channel": self.get_channel(sid).get("channel"),
            "parent_id": session_parent_id(session),
            "status": session_status(session),
            "children_running": sum(
                1 for kid in kids if session_status(kid) == "running"
            ),
            "children_count": len(kids),
        }

    def _children_of(self, sid: str) -> list[dict]:
        status, data = self._api(
            "GET", f"/api/session?parentID={quote(sid, safe='')}&limit=200")
        if status != 200 or not isinstance(data, dict):
            return []
        items = data.get("data") or []
        if not isinstance(items, list):
            return []
        children = [c for c in items if isinstance(c, dict)]
        children.sort(
            key=lambda s: (s.get("time") or {}).get("updated") or 0,
            reverse=True,
        )
        return children

    def session_tree(self, parts: list[str]):
        sid = parts[0] if isinstance(parts, (list, tuple)) and parts else str(parts)
        status, response = self._api("GET", f"/api/session/{sid}")
        if status != 200 or not isinstance(response, dict):
            return status, response if isinstance(response, dict) else {
                "error": "session not found"}
        session = response.get("data") if isinstance(response.get("data"), dict) else response
        if not isinstance(session, dict):
            return 404, {"error": "session not found"}
        sid = session.get("id") or sid
        session = {**session, "id": sid}
        children_raw = self._children_of(sid) if TREE_DEPTH_LIMIT >= 1 else []
        entries = [session] + children_raw
        with ThreadPoolExecutor(max_workers=min(5, len(entries) or 1)) as pool:
            futures = [
                pool.submit(self.session_title, entry.get("id") or "", entry)
                for entry in entries
            ]
            titles = [future.result() for future in futures]
        parent_item = self._session_item(
            session, titles[0], {sid: children_raw})
        children = [
            self._session_item(child, title, {})
            for child, title in zip(children_raw, titles[1:])
        ]
        return 200, {
            "session": parent_item,
            "children": children,
            "depth_limit": TREE_DEPTH_LIMIT,
        }

    def session_tool_calls(self, sid: str, limit: int = OPENCODE_MESSAGE_LIMIT_MAX) -> list[dict]:
        return self._session_tool_calls_impl(sid, limit)

    def _session_tool_calls_impl(self, sid: str, limit: int = OPENCODE_MESSAGE_LIMIT_MAX) -> list[dict]:
        status, response = self.session_history(sid, limit=limit, latest=True)
        if status != 200 or not isinstance(response, dict):
            return []
        raw = response.get("data")
        raw = raw if isinstance(raw, list) else []
        calls: list[dict] = []
        for msg in raw:
            if not isinstance(msg, dict) or msg.get("type") != "assistant":
                continue
            content = msg.get("content")
            if not isinstance(content, list):
                continue
            turn_time = _message_time(msg)
            for part in content:
                if not isinstance(part, dict) or part.get("type") != "tool":
                    continue
                name = part.get("name")
                if not isinstance(name, str) or not name.strip():
                    continue
                if name.strip().lower() not in ("shell", "bash"):
                    continue
                state = part.get("state")
                if not isinstance(state, dict):
                    continue
                status_name = state.get("status")
                if not isinstance(status_name, str) or not status_name.strip():
                    continue
                status_name = status_name.strip()
                part_time = part.get("time") if isinstance(part.get("time"), dict) else {}
                ran = part_time.get("ran")
                completed = part_time.get("completed")
                active = status_name.lower() in ("running", "streaming")
                long_running = (
                    isinstance(ran, (int, float)) and isinstance(completed, (int, float))
                    and completed - ran >= SHELL_LONG_RUNNING_MS
                )
                if not active and not long_running:
                    continue
                inp = state.get("input")
                command = ""
                if isinstance(inp, dict):
                    raw_cmd = inp.get("command")
                    if isinstance(raw_cmd, str):
                        command = raw_cmd
                elif isinstance(inp, str):
                    command = inp
                call_id = part.get("id")
                if not isinstance(call_id, str) or not call_id.strip():
                    call_id = part.get("callID")
                if not isinstance(call_id, str):
                    call_id = ""
                created = part_time.get("created")
                calls.append({
                    "id": call_id,
                    "tool": name.strip().lower(),
                    "command": command,
                    "status": status_name,
                    "output": _tool_call_output(state),
                    "time": created if isinstance(created, (int, float)) else turn_time,
                })
        return calls

    def session_detail(self, sid: str) -> tuple[int, dict]:
        status, response = self._api("GET", f"/api/session/{sid}")
        if status != 200 or not isinstance(response, dict):
            return status, response if isinstance(response, dict) else {"error": "session not found"}
        session = response.get("data") if isinstance(response.get("data"), dict) else response
        if not isinstance(session, dict):
            return 404, {"error": "session not found"}
        sid = session.get("id") or sid
        session = {**session, "id": sid}
        children = self._children_of(sid)
        detail = self._session_item(
            session, self.session_title(sid, session), {sid: children})
        detail["tool_calls"] = self.session_tool_calls(sid)
        return 200, detail

    def _history_cache_get(self,
        sid: str, updated: int, limit: int,
    ) -> tuple[list[dict] | None, int]:
        """Cached messages for `updated` when they cover `limit` or the full history."""
        with self._HISTORY_CACHE_LOCK:
            generation = self._HISTORY_CACHE_GEN.get(sid, 0)
            cached = self._HISTORY_CACHE.get(sid)
            if cached is not None and cached[0][0] == updated:
                cached_limit = cached[0][1]
                messages = cached[1]
                complete = bool(cached[2]) if len(cached) > 2 else False
                if cached_limit >= limit or complete or len(messages) >= limit:
                    return messages, generation
        return None, generation

    def _history_cache_set(self,
        sid: str,
        key: tuple[int, int],
        messages: list[dict],
        generation: int,
        complete: bool = False,
    ) -> None:
        with self._HISTORY_CACHE_LOCK:
            if self._HISTORY_CACHE_GEN.get(sid, 0) != generation:
                return
            cached = self._HISTORY_CACHE.get(sid)
            if cached is not None and cached[0][0] > key[0]:
                return
            if cached is not None and cached[0][0] == key[0]:
                old_complete = bool(cached[2]) if len(cached) > 2 else False
                if not complete and (old_complete or len(cached[1]) >= len(messages)):
                    return
            self._HISTORY_CACHE[sid] = (key, messages, complete)

    def _history_cache_invalidate(self, sid: str) -> None:
        with self._HISTORY_CACHE_LOCK:
            self._HISTORY_CACHE.pop(sid, None)
            self._TITLE_CACHE.pop(sid, None)
            self._HISTORY_CACHE_GEN[sid] = self._HISTORY_CACHE_GEN.get(sid, 0) + 1
        self._SESSION_SNAPSHOT = None
        self._SESSION_SNAPSHOT_SET = False

    def _history_cache_prune(self, ids: set[str]) -> None:
        with self._HISTORY_CACHE_LOCK:
            for sid in list(self._HISTORY_CACHE):
                if sid not in ids:
                    del self._HISTORY_CACHE[sid]
            for sid in list(self._TITLE_CACHE):
                if sid not in ids:
                    del self._TITLE_CACHE[sid]

    def session_messages(self, sid: str, updated, limit: int) -> list[dict]:
        """Latest `limit` messages of a session for the list preview; cached by updated.

        The cache holds the whole visible window of the fetch, so a later list
        request with a larger `history` limit reuses it instead of fetching again.
        """
        key = None
        generation = 0
        if isinstance(updated, int) and not isinstance(updated, bool) and updated > 0:
            key = (updated, limit)
            cached, generation = self._history_cache_get(sid, updated, limit)
            if cached is not None:
                return cached[-max(1, limit):]
        try:
            status, response, messages, complete = self._recent_turns(sid, limit)
            if status != 200:
                return []
        except Exception:
            return []
        if key is not None:
            self._history_cache_set(sid, key, messages, generation, complete)
        return messages[-max(1, limit):]

    def session_overview(self, limit: int = 20, history_limit: int = 0) -> list[dict]:
        """Sessions with derived titles, optionally latest messages, fetched concurrently."""
        sessions = self.list_sessions(limit, reuse_snapshot=history_limit > 0)
        ids = {s["id"] for s in sessions if s.get("id")}
        self._history_cache_prune(ids)
        if not sessions:
            return sessions
        history_futures = {}
        if history_limit > 0:
            workers = len(sessions)
            with ThreadPoolExecutor(max_workers=min(workers, HISTORY_WORKERS)) as pool:
                for s in sessions:
                    sid = s.get("id")
                    if not sid:
                        continue
                    history_futures[sid] = pool.submit(
                        self.session_messages, sid, s.get("updated"), history_limit)
        else:
            # A cold list still needs Lavish URLs from message text; scan the latest
            # window for sessions without a cached preview and remember what it finds.
            pending = [
                s for s in sessions
                if s.get("id") and self._cached_session_messages(s["id"], s.get("updated")) is None
            ]
            if pending:
                with ThreadPoolExecutor(max_workers=min(len(pending), HISTORY_WORKERS)) as pool:
                    futures = [
                        pool.submit(self.session_messages, s["id"], s.get("updated"), 1)
                        for s in pending
                    ]
                    for future in futures:
                        future.result()
        for s in sessions:
            sid = s.get("id")
            if history_limit > 0:
                history_future = history_futures.get(sid)
                s["messages"] = history_future.result() if history_future is not None else []
            messages = s.get("messages") if history_limit > 0 else None
            if messages is None:
                messages = self._cached_session_messages(sid, s.get("updated")) if sid else None
            pages = self.session_pages(sid, messages) if sid else []
            s["page"] = pages[-1]["url"] if pages else None
            s["pages"] = pages
        return sessions

    def create_session(self, title: str, agent: str = "general") -> tuple[int, dict]:
        body = {"title": title, "agent": agent, "location": {"directory": self.session_directory}}
        return self._api("POST", "/api/session", body=body)

    def list_models(self, directory: str | None = None) -> tuple[int, dict]:
        """Chat models for the session directory, cached briefly in memory."""
        directory = directory or self.session_directory
        now = time.monotonic()
        with self._MODEL_CACHE_LOCK:
            cached = self._MODEL_CACHE.get(directory)
            if cached is not None and now - cached[0] < MODEL_CACHE_TTL:
                return 200, {"models": [dict(m) for m in cached[1]]}
        status, response = self._api("GET", _model_list_path(directory))
        if status != 200:
            return status, {"error": _error_text(response, "model list unavailable")}
        if not isinstance(response, dict) or not isinstance(response.get("data"), list):
            return 502, {"error": "invalid model list from opencode"}
        models = []
        for info in response["data"]:
            if isinstance(info, dict) and info.get("type") not in (None, "chat"):
                continue
            model = parse_model(info)
            if model is not None:
                models.append(model)
        with self._MODEL_CACHE_LOCK:
            self._MODEL_CACHE[directory] = (now, models)
        return 200, {"models": [dict(m) for m in models]}

    def session_model(self, sid: str) -> tuple[int, dict]:
        status, response = self._api("GET", f"/api/session/{sid}")
        if status != 200:
            return status, {"error": _error_text(response, "session unavailable")}
        data = response.get("data") if isinstance(response, dict) else None
        if not isinstance(data, dict):
            return 502, {"error": "invalid session from opencode"}
        model = parse_model_ref(data.get("model"))
        if model is None:
            location = data.get("location")
            directory = location.get("directory") if isinstance(location, dict) else None
            if not isinstance(directory, str) or not directory.strip():
                directory = self.session_directory
            query = urlencode({"location[directory]": directory})
            status, default = self._api("GET", f"/api/model/default?{query}")
            if status != 200:
                return status, {"error": _error_text(default, "default model unavailable")}
            info = default.get("data") if isinstance(default, dict) else None
            if isinstance(info, dict):
                experimental = info.get("experimental")
                experimental = experimental if isinstance(experimental, dict) else {}
                variant = experimental.get("defaultVariant")
                if not isinstance(variant, str) or not variant.strip():
                    variant = "default"
                ref = parse_model_ref({
                    "id": info.get("id") or info.get("modelID"),
                    "providerID": info.get("providerID"),
                    "variant": variant,
                })
                if ref is not None:
                    model = ref
        if model is None:
            return 404, {"error": "no model set for session"}
        return 200, model

    def switch_session_model(self, sid: str, data: dict) -> tuple[int, dict]:
        ref = data.get("model") if isinstance(data, dict) else None
        if not isinstance(ref, dict):
            return 400, {"error": "model must be an object"}
        mid = ref.get("id")
        provider = ref.get("providerID")
        if not isinstance(mid, str) or not mid.strip():
            return 400, {"error": "model.id missing"}
        if not isinstance(provider, str) or not provider.strip():
            return 400, {"error": "model.providerID missing"}
        variant = ref.get("variant")
        if variant is not None and not isinstance(variant, str):
            return 400, {"error": "model.variant must be a string"}
        mid, provider = mid.strip(), provider.strip()
        variant = variant.strip() if isinstance(variant, str) else ""
        status, listing = self.list_models()
        if status != 200:
            return status, listing
        candidate = next((
            m for m in listing["models"]
            if m["id"] == mid and m["providerID"] == provider
        ), None)
        if candidate is None:
            return 400, {"error": f"unknown model: {provider}/{mid}"}
        if variant and variant != "default" and variant not in candidate["variants"]:
            return 400, {"error": f"unknown variant {variant} for {provider}/{mid}"}
        body = {"model": {"id": mid, "providerID": provider}}
        if variant:
            body["model"]["variant"] = variant
        status, response = self._api("POST", f"/api/session/{sid}/model", body=body)
        if status not in (200, 201, 204):
            return status, {"error": _error_text(response, "model switch failed")}
        return 200, {"id": mid, "providerID": provider, "variant": variant or "default"}

    def _recent_turns(self, sid: str, limit: int = 50):
        """Visible messages of one bounded raw window, oldest first.

        Returns `(status, response, messages, complete)`. `messages` is the whole
        visible window, not cut to `limit`, so callers can cache it and serve a
        later larger limit from the same fetch. `complete` is true when the raw
        window was not truncated, so `messages` is the session's full history.
        """
        wanted = max(1, limit)
        raw_limit = min(max(wanted * HISTORY_OVERFETCH, HISTORY_RAW_MIN), HISTORY_RAW_MAX)
        generation = self._page_generation(sid)
        while True:
            status, response = self.session_history(sid, raw_limit, latest=True)
            if status != 200 or not isinstance(response, dict):
                return status, response, [], False
            raw = response.get("data")
            raw = raw if isinstance(raw, list) else []
            truncated = len(raw) >= raw_limit
            messages = chat_turns(raw)
            # A window cut inside a multi-step answer starts with an incomplete assistant turn.
            if truncated:
                while messages and messages[0].get("role") == "assistant":
                    messages.pop(0)
            if len(messages) >= wanted or not truncated or raw_limit >= HISTORY_RAW_MAX:
                self.remember_page_entries(sid, pages_from_messages(messages), generation)
                return 200, response, messages, not truncated
            raw_limit = min(raw_limit * 2, HISTORY_RAW_MAX)

    def recent_messages(self, sid: str, limit: int = 50) -> tuple[int, dict | list | str]:
        """Latest `limit` visible chat messages, oldest first.

        opencode counts raw history entries, including blank assistant steps and idle
        messages, so fetch a bounded window and grow it only while fewer visible
        messages than requested were found.
        """
        status, response, messages, _ = self._recent_turns(sid, limit)
        if status != 200:
            return status, response
        return 200, {"messages": messages[-max(1, limit):]}

    def history_page(self, sid: str, limit: int = 50, before: str | None = None):
        """Older page of visible chat turns, following opencode's backward cursor.

        `before` is the opaque cursor from the previous page's `next`; an empty
        value starts at the newest page. Raw pages are consumed whole so `next`
        stays aligned. If a page starts inside a multi-step assistant turn, older
        pages are joined until that turn is whole. Duplicate raw ids across pages
        are dropped so overlapping page boundaries never repeat visible messages.
        """
        wanted = max(1, limit)
        raw_limit = min(max(wanted * HISTORY_OVERFETCH, HISTORY_RAW_MIN), HISTORY_RAW_MAX)
        generation = self._page_generation(sid)
        cursor = before or None
        raw: list = []
        seen_ids: set[str] = set()
        next_cursor = None
        turns: list[dict] = []
        while True:
            status, response = _message_page(sid, raw_limit, cursor)
            if status != 200 or not isinstance(response, dict):
                return status, response
            data = response.get("data")
            page = data if isinstance(data, list) else []
            cursor_info = response.get("cursor")
            page_next = cursor_info.get("next") if isinstance(cursor_info, dict) else None
            next_cursor = page_next if isinstance(page_next, str) and page_next else None
            oldest_first = []
            for msg in reversed(page):
                if isinstance(msg, dict):
                    mid = msg.get("id")
                    if isinstance(mid, str) and mid:
                        if mid in seen_ids:
                            continue
                        seen_ids.add(mid)
                oldest_first.append(msg)
            raw = oldest_first + raw
            turns = chat_turns(raw)
            if not page:
                next_cursor = None
                break
            if not next_cursor:
                break
            if (raw and _is_assistant(raw[0])) or len(turns) < wanted:
                cursor = next_cursor
                continue
            break
        self.remember_page_entries(sid, pages_from_messages(turns), generation)
        return 200, {"messages": turns, "next": next_cursor,
                     "has_more": next_cursor is not None}

    def session_history(self, sid: str, limit: int = 50, latest: bool = False) -> tuple[int, dict | list | str]:
        order = "desc" if latest else "asc"
        limit = min(limit, OPENCODE_MESSAGE_LIMIT_MAX)
        status, response = self._api("GET", f"/api/session/{sid}/message?order={order}&limit={limit}")
        if latest and isinstance(response, dict) and isinstance(response.get("data"), list):
            response = {**response, "data": list(reversed(response["data"]))}
        return status, response

    def history_window(self, sid: str, limit: int = HISTORY_HASH_LIMIT):
        generation = self._page_generation(sid)
        status, response = self.session_history(sid, limit, latest=True)
        if status != 200:
            return status, response, None
        raw = response.get("data") if isinstance(response, dict) else []
        raw = raw if isinstance(raw, list) else []
        self.remember_page_entries(sid, pages_from_messages(chat_turns(raw)), generation)
        return 200, response, raw

    def _page_path(self, sid: str) -> Path:
        return self.pages_dir / f"{_safe_sid(sid)}.json"

    def get_pages(self, sid: str) -> list[dict]:
        path = self._page_path(sid)
        if not path.exists():
            return []
        try:
            data = json.loads(path.read_text())
        except (OSError, json.JSONDecodeError):
            return []
        if not isinstance(data, list):
            return []
        return [p for p in data if isinstance(p, dict) and isinstance(p.get("url"), str)]

    def add_page(self, sid: str, url: str, title: str | None = None) -> tuple[dict, list[dict]]:
        url = url.strip()
        with self._session_lock(sid, "page"):
            pages = self.get_pages(sid)
            existing = next((p for p in pages if p.get("url") == url), None)
            if title is None:
                title = existing.get("title", "") if existing else ""
            pages = [p for p in pages if p.get("url") != url]
            entry = {"url": url, "title": title, "updated": _now_ms()}
            pages.append(entry)
            _atomic_write(self._page_path(sid), json.dumps(pages, ensure_ascii=False, indent=2))
        return entry, pages

    def _page_generation(self, sid: str) -> int:
        with self._HISTORY_CACHE_LOCK:
            return self._PAGE_GEN.get(sid, 0)

    def _delete_pages(self, sid: str) -> None:
        """Remove a session's page file and invalidate in-flight history writes."""
        with self._session_lock(sid, "page"):
            with self._HISTORY_CACHE_LOCK:
                self._PAGE_GEN[sid] = self._PAGE_GEN.get(sid, 0) + 1
            try:
                self._page_path(sid).unlink(missing_ok=True)
            except OSError:
                pass

    def remember_page_entries(self, sid: str, entries, generation: int | None = None) -> None:
        """Keep Lavish URLs found in messages without overwriting stored titles."""
        if not entries:
            return
        with self._session_lock(sid, "page"):
            if generation is not None:
                with self._HISTORY_CACHE_LOCK:
                    if self._PAGE_GEN.get(sid, 0) != generation:
                        return
            stored = self.get_pages(sid)
            pages = _merge_pages(stored, entries)
            if pages != stored:
                _atomic_write(self._page_path(sid), json.dumps(pages, ensure_ascii=False, indent=2))

    def remember_pages(self, sid: str, urls: list[str], timestamp=None,
                       generation: int | None = None) -> None:
        if not urls:
            return
        updated = timestamp if isinstance(timestamp, int) and not isinstance(timestamp, bool) else _now_ms()
        self.remember_page_entries(sid, [{"url": url, "updated": updated} for url in urls],
                              generation)

    def session_pages(self, sid: str, messages=None) -> list[dict]:
        return _merge_pages(self.get_pages(sid), pages_from_messages(messages))

    def _cached_session_messages(self, sid: str, updated=None):
        with self._HISTORY_CACHE_LOCK:
            cached = self._HISTORY_CACHE.get(sid)
        if cached is None:
            return None
        if isinstance(updated, int) and not isinstance(updated, bool) and cached[0][0] != updated:
            return None
        return cached[1]

    def latest_page_url(self, sid: str, messages=None) -> str | None:
        pages = self.session_pages(sid, messages)
        return pages[-1]["url"] if pages else None

    def car_page_for_session(self, sid: str, url: str | None = None,
                             form: dict | None = None) -> dict:
        """Fetch and convert the session's Lavish page; raises LookupError when absent."""
        if url is not None and not isinstance(url, str):
            raise ValueError("url must be a string")
        raw_url = url.strip() if isinstance(url, str) else ""
        if raw_url and not is_lavish_url(raw_url):
            raise ValueError("url must be an http(s) Lavish review URL on port 4387")
        if not raw_url:
            raw_url = self.latest_page_url(sid) or ""
        if not raw_url:
            raise LookupError("no Lavish page for session")
        stored = {page["url"]: page for page in self.get_pages(sid)}
        title = stored.get(raw_url, {}).get("title", "")
        html = self.fetch_lavish_html(raw_url)
        page = self.lavish_html_to_car_page(html, raw_url, title)
        if form:
            _car_page_apply_form(page, form)
            page["rows"] = _car_page_rows(page)
        return page

    def interact_with_car_page(self, sid: str, data: dict) -> dict:
        """Apply a car interaction, queue it for the Lavish agent and return the page."""
        url = data.get("url")
        if url is not None and not isinstance(url, str):
            raise ValueError("url must be a string")
        raw_url = url.strip() if isinstance(url, str) else ""
        if raw_url and not is_lavish_url(raw_url):
            raise ValueError("url must be an http(s) Lavish review URL on port 4387")
        if not raw_url:
            raw_url = self.latest_page_url(sid) or ""
        if not raw_url:
            raise LookupError("no Lavish page for session")
        element = data.get("element", data.get("element_id", data.get("elementId")))
        action = data.get("action", "tap")
        value = data.get("value", "")
        if value is None:
            value = ""
        if not isinstance(element, str) or not isinstance(action, str) or not isinstance(value, str):
            raise ValueError("element, action and value must be strings")
        stored = {page["url"]: page for page in self.get_pages(sid)}
        title = stored.get(raw_url, {}).get("title", "")
        html = self.fetch_lavish_html(raw_url)
        page = self.lavish_html_to_car_page(html, raw_url, title)
        _car_page_apply_form(page, data)
        updated, prompt, label = self.apply_car_page_interaction(
            page, element, action, value)
        selector = _car_page_selector(updated, _clean_text(element),
                                      _clean_text(action).lower(), value)
        self.post_lavish_prompt(raw_url, prompt, element, label, selector=selector)
        # The agent updates the Lavish artifact asynchronously; the car keeps the
        # immediate overlay state and refreshes the model on the next load.
        return updated

    def _session_lock(self, sid: str, kind: str) -> threading.RLock:
        key = (kind, _safe_sid(sid))
        with self._LOCKS_GUARD:
            lock = self._SESSION_LOCKS.get(key)
            if lock is None:
                lock = threading.RLock()
                self._SESSION_LOCKS[key] = lock
            return lock

    def _meta_path(self, sid: str) -> Path:
        return self.meta_dir / f"{_safe_sid(sid)}.json"

    def _card_path(self, sid: str) -> Path:
        return self.cards_dir / f"{_safe_sid(sid)}.json"

    def get_channel(self, sid: str) -> dict:
        path = self._meta_path(sid)
        if path.exists():
            try:
                return json.loads(path.read_text())
            except json.JSONDecodeError:
                pass
        return {}

    def set_channel(self, sid: str, profile: dict) -> dict:
        with self._session_lock(sid, "meta"):
            name = profile.get("channel") or "phone"
            if name not in CHANNELS:
                name = "phone"
            preset = dict(CHANNELS[name])
            inputs = profile.get("inputs")
            if isinstance(inputs, list):
                preset["inputs"] = [i for i in inputs if isinstance(i, str)]
            existing = self.get_channel(sid)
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
            _atomic_write(self._meta_path(sid), json.dumps(data, ensure_ascii=False, indent=2))
            return data

    def context_card(self, sid: str) -> str:
        """Compact card put in front of every sentence."""
        c = self.get_channel(sid)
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

    def get_card(self, sid: str) -> dict | None:
        path = self._card_path(sid)
        if not path.exists():
            return None
        try:
            card = json.loads(path.read_text())
        except json.JSONDecodeError:
            return None
        if not isinstance(card, dict) or card.get("closed"):
            return None
        return card

    def set_card(self, sid: str, card: dict) -> dict:
        _atomic_write(self._card_path(sid), json.dumps(card, ensure_ascii=False, indent=2))
        return card

    def _turn_path(self, sid: str) -> Path:
        return self.turns_dir / f"{_safe_sid(sid)}.json"

    def _read_turn(self, sid: str) -> dict | None:
        path = self._turn_path(sid)
        if not path.exists():
            return None
        try:
            turn = json.loads(path.read_text())
        except (OSError, json.JSONDecodeError):
            return None
        if not isinstance(turn, dict) or not turn.get("id"):
            return None
        return turn

    def _write_turn(self, sid: str, turn: dict) -> None:
        self.turns_dir.mkdir(parents=True, exist_ok=True)
        _atomic_write(self._turn_path(sid), json.dumps(turn, ensure_ascii=False, indent=2))

    def get_turn(self, sid: str) -> dict | None:
        with self._TURN_LOCK:
            return self._read_turn(sid)

    def set_turn(self, sid: str, turn: dict) -> dict:
        with self._TURN_LOCK:
            self._write_turn(sid, turn)
        return turn

    def _update_turn(self, sid: str, turn_id: str, only_state: str | None = None,
                     **fields) -> bool:
        """Update a stored turn; False when it was deleted or belongs to another turn."""
        with self._TURN_LOCK:
            turn = self._read_turn(sid)
            if not turn or turn.get("id") != turn_id:
                return False
            if only_state is not None and turn.get("state") != only_state:
                return False
            turn.update(fields)
            self._write_turn(sid, turn)
            return True

    def _monitor_turn(self, sid: str, turn_id: str, user_time,
                      user_id: str | None = None,
                      done: threading.Event | None = None,
                      generation: int | None = None) -> None:
        """Wait for the turn in the background, polling its partial text meanwhile."""
        key = (sid, turn_id)
        if generation is None:
            generation = self._page_generation(sid)
        stop_partial = threading.Event()

        def poll_partial() -> None:
            while not stop_partial.wait(self.PARTIAL_POLL):
                turn = self.get_turn(sid)
                if not turn or turn.get("id") != turn_id or turn.get("state") != "pending":
                    return
                status, response = self.session_history(sid)
                if status != 200 or not isinstance(response, dict):
                    continue
                raw = response.get("data")
                raw = raw if isinstance(raw, list) else []
                partial, _, _ = turn_answer(raw, user_time, user_id)
                activity = turn_activity(raw, user_time, user_id)
                fields = {}
                if partial and partial != turn.get("partial"):
                    fields["partial"] = partial
                if activity is not None and activity != turn.get("activity"):
                    fields["activity"] = activity
                if fields:
                    self._update_turn(sid, turn_id, only_state="pending", **fields)

        poller = threading.Thread(target=poll_partial, daemon=True)
        poller.start()
        try:
            while True:
                turn = self.get_turn(sid)
                if not turn or turn.get("id") != turn_id:
                    return
                status, response = wait_for_turn(sid)
                if status in (200, 204):
                    break
                if status == 504:
                    time.sleep(self.WAIT_RETRY)
                    continue
                stop_partial.set()
                self._update_turn(sid, turn_id, state="failed",
                             error=_error_text(response, "turn timed out or failed"),
                             partial="", activity=None)
                return
            stop_partial.set()
            status, response = self.session_history(sid)
            if status != 200:
                self._update_turn(sid, turn_id, state="failed",
                             error=_error_text(response, "history failed"),
                             partial="", activity=None)
                return
            raw = response.get("data") if isinstance(response, dict) else []
            answer, failure, answer_time = turn_answer(raw or [], user_time, user_id)
            if failure:
                self._update_turn(sid, turn_id, state="failed", error=failure,
                             partial="", activity=None)
                return
            if self._update_turn(sid, turn_id, state="done", answer=answer,
                            time=answer_time or 0, error=None, partial="",
                            activity=None):
                # Only record pages while the turn (and its session file) still exists.
                self.remember_pages(sid, extract_lavish_urls(answer), answer_time,
                               generation)
        except Exception as exc:
            stop_partial.set()
            self._update_turn(sid, turn_id, state="failed",
                         error=str(exc) or "turn failed", partial="", activity=None)
        finally:
            stop_partial.set()
            poller.join(timeout=1.0)
            with self._ACTIVE_LOCK:
                self._ACTIVE_TURNS.discard(key)
            if done is not None:
                done.set()

    def start_turn_monitor(self, sid: str, turn: dict,
                           done: threading.Event | None = None,
                           generation: int | None = None) -> None:
        key = (sid, turn["id"])
        with self._ACTIVE_LOCK:
            if key in self._ACTIVE_TURNS:
                return
            self._ACTIVE_TURNS.add(key)
        if generation is None:
            generation = self._page_generation(sid)
        user = turn.get("user") if isinstance(turn.get("user"), dict) else {}
        user_id = turn.get("user_id") if isinstance(turn.get("user_id"), str) else None
        thread = threading.Thread(
            target=self._monitor_turn,
            args=(sid, turn["id"], user.get("time"), user_id, done, generation),
            daemon=True,
        )
        thread.start()

    # -- audio use cases -----------------------------------------------------
    def go_api_key(self) -> str:
        """OpenCode Go key: the environment first, then the opencode auth store."""
        key = os.environ.get(GO_KEY_ENV, "").strip()
        if key:
            return key
        if self._GO_KEY:
            return self._GO_KEY
        # Only a non-empty key is cached: after a transient store error, or when
        # the owner stores the key later, the next voice message retries.
        try:
            # shortcut: opencode keeps its logins in the SQLite credential table;
            # upgrade this read if that schema ever changes.
            with contextlib.closing(sqlite3.connect(
                    f"file:{self.GO_AUTH_DB}?mode=ro", uri=True)) as db:
                row = db.execute(
                    "select value from credential "
                    "where integration_id = 'opencode-go' and active = 1"
                ).fetchone()
            stored = json.loads(row[0]) if row else None
            if isinstance(stored, dict):
                self._GO_KEY = str(stored.get("key") or "").strip() or None
        except (sqlite3.Error, OSError, ValueError):
            self._GO_KEY = None
        return self._GO_KEY or ""

    def pcm_to_wav(self, pcm: bytes, rate: int | None = None) -> bytes:
        """Wrap mono s16le PCM in a WAV container with the stdlib wave module."""
        buffer = io.BytesIO()
        with wave.open(buffer, "wb") as wav:
            wav.setnchannels(1)
            wav.setsampwidth(2)
            wav.setframerate(self.AUDIO_RATE if rate is None else rate)
            wav.writeframes(pcm)
        return buffer.getvalue()

    def pcm_chunks(self, pcm: bytes) -> list[bytes]:
        """Split PCM into AUDIO_CHUNK_SECONDS pieces, one Go request each."""
        # shortcut: a fixed boundary can cut a word; upgrade to silence detection
        # if long dictations show it.
        step = self.AUDIO_RATE * 2 * self.AUDIO_CHUNK_SECONDS
        return [pcm[start:start + step] for start in range(0, len(pcm), step)]

    def audio_pcm(self, body: bytes, content_type: str) -> bytes:
        """16 kHz mono s16le PCM from a raw or WAV upload."""
        kind, payload = _audio_payload(body, content_type)
        if kind == "pcm":
            if len(payload) % 2:
                raise ValueError("PCM must be signed 16-bit samples")
            return payload
        try:
            with wave.open(io.BytesIO(payload), "rb") as wav:
                params = (wav.getnchannels(), wav.getsampwidth(), wav.getframerate())
                if params != (1, 2, self.AUDIO_RATE):
                    raise ValueError(
                        f"WAV must be {self.AUDIO_RATE} Hz mono 16-bit, got "
                        f"{params[2]} Hz, {params[0]} channels, {8 * params[1]}-bit")
                return wav.readframes(wav.getnframes())
        except (wave.Error, EOFError) as exc:
            raise ValueError(f"invalid WAV: {exc}") from exc

    def go_transcribe(self, wav: bytes, key: str, session: str) -> tuple[int, str]:
        """One transcription request; returns (status, transcript or error)."""
        body = {
            "model": self.AUDIO_MODEL,
            "messages": [{
                "role": "user",
                "content": [
                    {"type": "text", "text": self.AUDIO_INSTRUCTION},
                    {"type": "input_audio", "input_audio": {
                        "data": base64.b64encode(wav).decode("ascii"),
                        "format": "wav",
                    }},
                ],
            }],
        }
        request = urllib.request.Request(
            self.GO_INFERENCE_URL,
            data=json.dumps(body).encode(),
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {key}",
                # Go rejects requests without a stable session header.
                "x-opencode-session": session,
                "User-Agent": "agent-everywhere/0.1",
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=self.AUDIO_TIMEOUT) as response:
                raw = response.read()
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", "replace").strip()
            return 502, f"OpenCode Go HTTP {exc.code}: {detail[:300] or exc.reason}"
        except (urllib.error.URLError, OSError) as exc:
            reason = getattr(exc, "reason", exc)
            if isinstance(reason, TimeoutError) or isinstance(exc, TimeoutError):
                return 504, f"OpenCode Go timed out after {self.AUDIO_TIMEOUT} s"
            return 502, f"OpenCode Go unreachable: {reason}"
        try:
            data = json.loads(raw)
        except (json.JSONDecodeError, UnicodeDecodeError):
            return 502, "OpenCode Go returned no JSON"
        message = {}
        if isinstance(data, dict):
            choices = data.get("choices")
            if isinstance(choices, list) and choices and isinstance(choices[0], dict):
                message = choices[0].get("message") or {}
        content = message.get("content") if isinstance(message, dict) else None
        if isinstance(content, list):
            content = "".join(
                part.get("text") or "" for part in content
                if isinstance(part, dict) and part.get("type") in ("text", "output_text"))
        text = clean_transcript(content) if isinstance(content, str) else ""
        if not text:
            error = data.get("error") if isinstance(data, dict) else None
            return 502, f"OpenCode Go returned no transcript: {_error_text(error, 'empty answer')}"
        return 200, text

    def transcribe_pcm(self, pcm: bytes, session: str) -> tuple[int, str]:
        """Transcript of 16 kHz mono PCM through OpenCode Go, chunk by chunk."""
        key = self.go_api_key()
        if not key:
            return 503, (f"OpenCode Go key missing: set {GO_KEY_ENV} or store it "
                         "with `opencode auth`")
        texts = []
        for chunk in self.pcm_chunks(pcm):
            status, text = self.go_transcribe(self.pcm_to_wav(chunk), key, session)
            if status != 200:
                return status, text
            texts.append(text)
        return 200, " ".join(texts).strip()


# ---------------------------------------------------------------- audio

# What the bridge can read: WAV or raw 16 kHz mono s16le PCM.
_AUDIO_TYPES = {
    "audio/wav": "wav", "audio/x-wav": "wav", "audio/wave": "wav",
    "audio/l16": "pcm", "audio/pcm": "pcm", "application/octet-stream": "pcm",
}
_AUDIO_SUFFIXES = ((".wav", "wav"), (".pcm", "pcm"), (".raw", "pcm"), (".l16", "pcm"))


def _audio_kind(content_type: str, filename: str = "") -> str | None:
    """wav or pcm for an accepted upload, None for a non-audio part.

    Raises ValueError for an audio part in a format the bridge cannot read
    (for example MP3): wrapping it as PCM would send noise to the model.
    """
    ctype = (content_type or "").split(";")[0].strip().lower()
    name = (filename or "").lower()
    for suffix, kind in _AUDIO_SUFFIXES:
        if name.endswith(suffix):
            return kind
    if ctype in _AUDIO_TYPES:
        return _AUDIO_TYPES[ctype]
    if ctype.startswith("audio/"):
        raise ValueError(
            f"unsupported audio type {ctype}: send audio/l16, audio/wav "
            "or multipart/form-data")
    return None


def _audio_payload(body: bytes, content_type: str) -> tuple[str, bytes]:
    """(kind, bytes) of a raw PCM or WAV upload; multipart is unwrapped."""
    ctype = (content_type or "").split(";")[0].strip().lower()
    if ctype == "multipart/form-data":
        message = BytesParser().parsebytes(
            b"Content-Type: " + content_type.encode("utf-8", "replace")
            + b"\r\n\r\n" + body)
        for part in message.walk():
            kind = _audio_kind(part.get_content_type(), part.get_filename() or "")
            if kind is None:
                continue
            payload = part.get_payload(decode=True)
            if payload:
                return kind, payload
        raise ValueError("multipart body has no audio part")
    kind = _audio_kind(ctype)
    if kind is not None:
        return kind, body
    raise ValueError(
        f"unsupported audio type {ctype or '(none)'}: send audio/l16, audio/wav "
        "or multipart/form-data")


# Models sometimes prefix the answer with a label even when the instruction
# says to return only the text; the label is not part of what the user said.
_TRANSCRIPT_LABEL = re.compile(
    r"^(?:transkript|transcript|transcription)\s*:\s*", re.IGNORECASE)


def clean_transcript(text: str) -> str:
    """Model answer without a leading 'Transkript:' label and outer blanks."""
    return _TRANSCRIPT_LABEL.sub("", text.strip()).strip()



# ---------------------------------------------------------------- HTTP

class ThreadingHTTPServer(_ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, server_address, handler_cls, bridge: "Bridge | None" = None,
                 **kwargs):
        super().__init__(server_address, handler_cls, **kwargs)
        self.bridge = bridge if bridge is not None else _default_bridge()

    def handle_error(self, request, client_address):
        exc = sys.exc_info()[1]
        if isinstance(exc, (BrokenPipeError, ConnectionResetError, ConnectionAbortedError)):
            return
        super().handle_error(request, client_address)


class Handler(BaseHTTPRequestHandler):
    server_version = "agent-everywhere/0.1"

    @property
    def bridge(self) -> "Bridge":
        return getattr(self.server, "bridge", None) or _default_bridge()

    def _send(self, code: int, data, use_gzip: bool = False) -> None:
        raw = data if isinstance(data, bytes) else json.dumps(
            data, ensure_ascii=False).encode()
        if use_gzip:
            raw = gzip.compress(raw)
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            if use_gzip:
                self.send_header("Content-Encoding", "gzip")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            # The client closed the connection before reading the response.
            pass

    def _content_length(self) -> int:
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            raise ValueError("invalid Content-Length")
        if length < 0:
            raise ValueError("invalid Content-Length")
        return length

    def _read(self) -> dict:
        length = self._content_length()
        if not length:
            return {}
        try:
            data = json.loads(self.rfile.read(length) or b"{}")
        except (json.JSONDecodeError, UnicodeDecodeError):
            raise ValueError("body must be JSON")
        if not isinstance(data, dict):
            raise ValueError("body must be a JSON object")
        return data

    def _discard(self, length: int) -> None:
        """Consume a declared body in bounded chunks so the client can finish writing."""
        remaining = length
        while remaining > 0:
            chunk = self.rfile.read(min(remaining, 64 * 1024))
            if not chunk:
                return
            remaining -= len(chunk)

    def _read_body(self, limit: int) -> bytes:
        length = self._content_length()
        if length > limit:
            # Drain the body before answering; closing the connection while the
            # client still writes turns the 413 into a broken pipe on its side.
            self._discard(length)
            raise OverflowError(f"body larger than {limit} bytes")
        return self.rfile.read(length) if length else b""

    def _post_audio(self, sid: str) -> None:
        try:
            body = self._read_body(self.bridge.AUDIO_MAX_BYTES)
        except OverflowError as exc:
            return self._send(413, {"error": str(exc)})
        except ValueError as exc:
            return self._send(400, {"error": str(exc)})
        return self._send(*self.bridge.audio(
            sid, body, self.headers.get("Content-Type") or ""))

    def log_message(self, fmt, *args):  # stay quiet
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    # -- routes: parse the path, hand the work to the bridge
    def do_GET(self):
        path = urlparse(self.path)
        parts = [p for p in path.path.split("/") if p]
        bridge = self.bridge

        if parts == ["health"]:
            return self._send(*bridge.health())

        if parts == ["models"]:
            return self._send(*bridge.list_models())

        if parts == ["sessions"]:
            query = parse_qs(path.query)
            try:
                limit = int((query.get("limit") or ["20"])[0])
                history_limit = int((query.get("history") or ["0"])[0])
            except ValueError:
                return self._send(400, {"error": "limit and history must be numbers"})
            if history_limit < 0:
                history_limit = 0
            return self._send(200, {"sessions": bridge.session_overview(limit, history_limit)})

        if len(parts) in (3, 4) and parts[0] == "sessions" and parts[2] in ("turn", "turns"):
            if len(parts) == 4:
                wanted = parts[3]
            else:
                query = parse_qs(path.query)
                wanted = (query.get("turn") or query.get("id") or [None])[0]
            return self._send(*bridge.turn(parts[1], wanted))

        if len(parts) == 4 and parts[0] == "sessions" and parts[2] == "history" and parts[3] == "hash":
            return self._send(*bridge.history_hash_route(parts[1]))

        if len(parts) == 3 and parts[0] == "sessions":
            sid, leaf = parts[1], parts[2]
            if leaf == "channel":
                return self._send(200, bridge.get_channel(sid) or {"channel": None})
            if leaf == "model":
                return self._send(*bridge.session_model(sid))
            if leaf == "card":
                card = bridge.get_card(sid)
                if card is None:
                    return self._send(404, {"error": "no card for session"})
                encodings = self.headers.get("Accept-Encoding", "")
                wants_gzip = any(
                    part.split(";")[0].strip().lower() == "gzip"
                    for part in encodings.split(",")
                )
                return self._send(200, card, use_gzip=wants_gzip)
            if leaf == "history":
                query = parse_qs(path.query, keep_blank_values=True)
                try:
                    limit = int((query.get("limit") or ["50"])[0])
                except ValueError:
                    return self._send(400, {"error": "limit must be a number"})
                if limit < 0:
                    limit = 0
                if "after" in query:
                    after = (query.get("after") or [""])[0]
                    return self._send(*bridge.history_delta(sid, after, limit))
                if "before" in query:
                    before = (query.get("before") or [""])[0] or None
                    return self._send(*bridge.history_page(sid, limit, before))
                return self._send(*bridge.recent_messages(sid, limit))
            if leaf in ("car-page", "carpage", "car_page"):
                query = parse_qs(path.query)
                url = (query.get("url") or [""])[0] or None
                return self._send(*bridge.car_page(sid, url))

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "tree":
            status, payload = bridge.session_tree([parts[1]])
            return self._send(status, payload)

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "tools":
            return self._send(200, {"tool_calls": bridge.session_tool_calls(parts[1])})

        if len(parts) == 2 and parts[0] == "sessions":
            status, payload = bridge.session_detail(parts[1])
            return self._send(status, payload)

        return self._send(404, {"error": "unknown path"})

    def do_POST(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "audio":
            return self._post_audio(parts[1])
        try:
            data = self._read()
        except ValueError as exc:
            return self._send(400, {"error": str(exc)})
        bridge = self.bridge

        if parts == ["sessions"]:
            return self._send(*bridge.create(data))

        if len(parts) == 3 and parts[0] == "sessions":
            sid, leaf = parts[1], parts[2]
            if leaf == "say":
                return self._send(*bridge.say(sid, data))
            if leaf == "channel":
                return self._send(200, bridge.set_channel(sid, data))
            if leaf == "model":
                return self._send(*bridge.switch_session_model(sid, data))
            if leaf == "page":
                return self._send(*bridge.pages(sid, data))
            if leaf == "card":
                return self._send(*bridge.card(sid, data))
            if leaf == "decision":
                return self._send(*bridge.decision(sid, data))

        if len(parts) == 4 and parts[0] == "sessions" and parts[2] == "page" \
                and parts[3] in ("interaction", "interact"):
            return self._send(*bridge.interact(parts[1], data))

        if len(parts) == 3 and parts[0] == "sessions" \
                and parts[2] in ("car-page", "carpage", "car_page"):
            return self._send(*bridge.car_page(parts[1], data.get("url"), data))

        return self._send(404, {"error": "unknown path"})

    def do_DELETE(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        if len(parts) == 2 and parts[0] == "sessions":
            return self._send(*self.bridge.delete(parts[1]))
        return self._send(404, {"error": "unknown path"})


def _default_bridge() -> Bridge:
    return _DEFAULT_BRIDGE


_DEFAULT_BRIDGE = Bridge()
STATE = _DEFAULT_BRIDGE.state
META = _DEFAULT_BRIDGE.meta_dir
CARDS = _DEFAULT_BRIDGE.cards_dir
TURNS = _DEFAULT_BRIDGE.turns_dir
PAGES = _DEFAULT_BRIDGE.pages_dir


def __getattr__(name):
    """Module-level names stay bound to the default bridge."""
    try:
        return getattr(_DEFAULT_BRIDGE, name)
    except AttributeError:
        raise AttributeError(name) from None


def main() -> int:
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8787)
    a = p.parse_args()
    bridge = _default_bridge()
    bridge.meta_dir.mkdir(parents=True, exist_ok=True)
    srv = ThreadingHTTPServer((a.host, a.port), Handler, bridge=bridge)
    print(f"agent-everywhere on http://{a.host}:{a.port}  (state: {bridge.state})",
          flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("stopped")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
