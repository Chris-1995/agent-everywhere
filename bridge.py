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
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer as _ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlencode, urlparse

STATE = Path(os.environ.get("AGENT_EVERYWHERE_STATE", Path.home() / ".local/share/agent-everywhere"))
META = STATE / "meta"
CARDS = STATE / "cards"
TURNS = STATE / "turns"
PAGES = STATE / "pages"
OPENCODE = os.environ.get("OPENCODE_BIN", "opencode")
SESSION_DIRECTORY = os.environ.get("AGENT_EVERYWHERE_SESSION_DIRECTORY", "").strip() or "/home/pi/code"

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
# Bumped when a session's page file is deleted, so an in-flight history fetch
# cannot write the file back after the delete.
_PAGE_GEN: dict[str, int] = {}
TURN_GRACE = 1.0
WAIT_RETRY = 1.0
PARTIAL_POLL = 0.5
# The opencode model catalog changes rarely; a short cache keeps repeated
# /models and model-switch validation calls off the 0.5 s subprocess path.
MODEL_CACHE_TTL = 60
_MODEL_CACHE: dict[str, tuple[float, list[dict]]] = {}
_MODEL_CACHE_LOCK = threading.Lock()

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


def _title_state_forget(sid: str) -> None:
    with _HISTORY_CACHE_LOCK:
        _TITLE_STATE.pop(sid, None)


def _title_state_prune(ids: set[str]) -> None:
    with _HISTORY_CACHE_LOCK:
        for sid in list(_TITLE_STATE):
            if sid not in ids:
                del _TITLE_STATE[sid]


def _title_state_set(sid: str, title: str = "",
                     pending: bool = False, settled: bool = False) -> None:
    with _HISTORY_CACHE_LOCK:
        _TITLE_STATE[sid] = {
            "pending": pending,
            "settled": settled,
            "title": title,
        }


def _title_pending(sid: str) -> bool:
    with _HISTORY_CACHE_LOCK:
        state = _TITLE_STATE.get(sid) or {}
        return bool(state.get("pending")) and not state.get("settled")


def _write_title(sid: str, title: str) -> bool:
    """Write a derived title back to opencode once, if it is not set yet."""
    if not sid or not title:
        return False
    with _session_lock(sid, "title"):
        with _HISTORY_CACHE_LOCK:
            state = _TITLE_STATE.get(sid) or {}
            if state.get("settled"):
                return False
        status, response = _api("GET", f"/api/session/{sid}")
        session = response.get("data") if status == 200 and isinstance(response, dict) else None
        if not isinstance(session, dict):
            return False
        existing = _stored_title(session)
        if existing:
            _title_state_set(sid, existing, settled=True)
            return False
        status, _ = _api("PATCH", f"/api/session/{sid}", body={"title": title})
        if status not in (200, 201, 204):
            return False
        _title_state_set(sid, title, settled=True)
        return True


def _derive_and_write_title(sid: str, updated) -> str:
    title = _derive_title(sid, updated)
    if title:
        _write_title(sid, title)
    return title


def _write_title_from_history(sid: str) -> bool:
    """Write the first user line back after a prompt on a blank-title session."""
    if not _title_pending(sid):
        return False
    title = _derive_title(sid, None)
    if not title:
        return False
    return _write_title(sid, title)


def session_title(sid: str, session: dict) -> str:
    title = _stored_title(session)
    if title:
        if sid:
            _title_state_forget(sid)
        return title
    if not sid:
        return ""
    with _HISTORY_CACHE_LOCK:
        state = _TITLE_STATE.get(sid) or {}
        fallback = state.get("title") or ""
        if not fallback and not state.get("settled"):
            _TITLE_STATE[sid] = {
                "pending": True,
                "settled": False,
                "title": state.get("title") or "",
            }
    if fallback:
        return fallback
    return _derive_and_write_title(sid, (session.get("time") or {}).get("updated"))


def _needs_title(session: dict) -> bool:
    title = (session.get("title") or "").strip()
    return not title or title.lower() in GENERIC_TITLES


def list_sessions(limit: int = 20) -> list[dict]:
    status, data = _api("GET", "/api/session")
    if status != 200 or not isinstance(data, dict):
        return []
    raw = data.get("data") or []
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
        ts = s.get("time") or {}
        sid = s.get("id") or ""
        if sid and not _needs_title(s):
            _title_state_forget(sid)
        result.append({
            "id": s.get("id"),
            "title": title,
            "agent": s.get("agent"),
            "kind": session_kind(sid, s),
            "updated": ts.get("updated"),
            "channel": get_channel(sid).get("channel"),
        })
    return result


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
    sessions = list_sessions(limit)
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


def list_models(directory: str | None = None) -> tuple[int, dict]:
    """Chat models for the session directory, cached briefly in memory."""
    directory = directory or SESSION_DIRECTORY
    now = time.monotonic()
    with _MODEL_CACHE_LOCK:
        cached = _MODEL_CACHE.get(directory)
        if cached is not None and now - cached[0] < MODEL_CACHE_TTL:
            return 200, {"models": [dict(m) for m in cached[1]]}
    status, response = _api("GET", _model_list_path(directory))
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
    with _MODEL_CACHE_LOCK:
        _MODEL_CACHE[directory] = (now, models)
    return 200, {"models": [dict(m) for m in models]}


def session_model(sid: str) -> tuple[int, dict]:
    status, response = _api("GET", f"/api/session/{sid}")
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
            directory = SESSION_DIRECTORY
        query = urlencode({"location[directory]": directory})
        status, default = _api("GET", f"/api/model/default?{query}")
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


def switch_session_model(sid: str, data: dict) -> tuple[int, dict]:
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
    status, listing = list_models()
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
    status, response = _api("POST", f"/api/session/{sid}/model", body=body)
    if status not in (200, 201, 204):
        return status, {"error": _error_text(response, "model switch failed")}
    return 200, {"id": mid, "providerID": provider, "variant": variant or "default"}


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
    generation = _page_generation(sid)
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
            remember_page_entries(sid, pages_from_messages(messages), generation)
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
    generation = _page_generation(sid)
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
    remember_page_entries(sid, pages_from_messages(turns), generation)
    return 200, {"messages": turns, "next": next_cursor,
                 "has_more": next_cursor is not None}


def wait_for_turn(sid: str) -> tuple[int, dict | list | str]:
    return _api("POST", f"/api/experimental/session/{sid}/wait", timeout=WAIT_TIMEOUT)


def _message_time(msg: dict):
    ts = msg.get("time")
    return ts.get("created") if isinstance(ts, dict) else ts


_HASH_MOD = (1 << 61) - 1
_HASH_BASES = (911382323, 972663749)


def _history_fingerprint(msg) -> str:
    # Include the whole message so in-place updates (text, completed time,
    # streamed steps) change the hash even when id and time.created stay equal.
    return json.dumps(msg, sort_keys=True, ensure_ascii=False, default=str, separators=(",", ":"))


def _history_digest(msg) -> int:
    fingerprint = _history_fingerprint(msg).encode("utf-8")
    return int.from_bytes(hashlib.sha256(fingerprint).digest(), "big") % _HASH_MOD


class _HistoryHashIndex:
    """Polynomial prefix hashes over per-message digests: any window is O(1)."""

    def __init__(self, raw: list):
        self.length = len(raw)
        digests = [_history_digest(msg) for msg in raw]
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


def history_hash(raw: list) -> str:
    return _HistoryHashIndex(raw).range_hash(0, len(raw))


def history_window_hash(raw: list) -> str:
    """Hash of the canonical latest window, shared by /history/hash and ?after."""
    return _HistoryHashIndex(raw).window_hash()


def _find_history_end(raw: list, after: str, truncated: bool,
                      index: _HistoryHashIndex | None = None) -> int | None:
    """Index just past the cached history window that matches `after`.

    The canonical window slides once a session has more than HISTORY_HASH_LIMIT
    raw messages, so the cached hash is matched against windows ending at each
    newer boundary instead of only as a prefix from the fetched window start.
    """
    index = index or _HistoryHashIndex(raw)
    max_back = min(index.length - 1, HISTORY_HASH_LOOKBACK)
    for back in range(1, max_back + 1):
        end = index.length - back
        if truncated and end < HISTORY_HASH_LIMIT:
            break
        start = max(0, end - HISTORY_HASH_LIMIT)
        if index.range_hash(start, end) == after:
            return end
    return None


def history_window(sid: str, limit: int = HISTORY_HASH_LIMIT):
    generation = _page_generation(sid)
    status, response = session_history(sid, limit, latest=True)
    if status != 200:
        return status, response, None
    raw = response.get("data") if isinstance(response, dict) else []
    raw = raw if isinstance(raw, list) else []
    remember_page_entries(sid, pages_from_messages(chat_turns(raw)), generation)
    return 200, response, raw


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
    r"https?://[^\s<>()\[\]{}\"'`*_~]*:4387/session/[^\s<>()\[\]{}\"'`*_~]+"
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


def get_pages(sid: str) -> list[dict]:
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


def add_page(sid: str, url: str, title: str | None = None) -> tuple[dict, list[dict]]:
    url = url.strip()
    with _session_lock(sid, "page"):
        pages = get_pages(sid)
        existing = next((p for p in pages if p.get("url") == url), None)
        if title is None:
            title = existing.get("title", "") if existing else ""
        pages = [p for p in pages if p.get("url") != url]
        entry = {"url": url, "title": title, "updated": _now_ms()}
        pages.append(entry)
        _atomic_write(_page_path(sid), json.dumps(pages, ensure_ascii=False, indent=2))
    return entry, pages


def _page_generation(sid: str) -> int:
    with _HISTORY_CACHE_LOCK:
        return _PAGE_GEN.get(sid, 0)


def _delete_pages(sid: str) -> None:
    """Remove a session's page file and invalidate in-flight history writes."""
    with _session_lock(sid, "page"):
        with _HISTORY_CACHE_LOCK:
            _PAGE_GEN[sid] = _PAGE_GEN.get(sid, 0) + 1
        try:
            _page_path(sid).unlink(missing_ok=True)
        except OSError:
            pass


def remember_page_entries(sid: str, entries, generation: int | None = None) -> None:
    """Keep Lavish URLs found in messages without overwriting stored titles."""
    if not entries:
        return
    with _session_lock(sid, "page"):
        if generation is not None:
            with _HISTORY_CACHE_LOCK:
                if _PAGE_GEN.get(sid, 0) != generation:
                    return
        stored = get_pages(sid)
        pages = _merge_pages(stored, entries)
        if pages != stored:
            _atomic_write(_page_path(sid), json.dumps(pages, ensure_ascii=False, indent=2))


def remember_pages(sid: str, urls: list[str], timestamp=None,
                   generation: int | None = None) -> None:
    if not urls:
        return
    updated = timestamp if isinstance(timestamp, int) and not isinstance(timestamp, bool) else _now_ms()
    remember_page_entries(sid, [{"url": url, "updated": updated} for url in urls],
                          generation)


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


def session_pages(sid: str, messages=None) -> list[dict]:
    return _merge_pages(get_pages(sid), pages_from_messages(messages))


def _cached_session_messages(sid: str, updated=None):
    with _HISTORY_CACHE_LOCK:
        cached = _HISTORY_CACHE.get(sid)
    if cached is None:
        return None
    if isinstance(updated, int) and not isinstance(updated, bool) and cached[0][0] != updated:
        return None
    return cached[1]


# ------------------------------------------------------------ channel profile

_LOCKS_GUARD = threading.Lock()
_SESSION_LOCKS: dict[tuple[str, str], threading.RLock] = {}


def _safe_sid(sid: str) -> str:
    return "".join(c for c in sid if c.isalnum() or c in "_-")


def _session_lock(sid: str, kind: str) -> threading.RLock:
    key = (kind, _safe_sid(sid))
    with _LOCKS_GUARD:
        lock = _SESSION_LOCKS.get(key)
        if lock is None:
            lock = threading.RLock()
            _SESSION_LOCKS[key] = lock
        return lock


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
    with _session_lock(sid, "meta"):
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
        _atomic_write(_meta_path(sid), json.dumps(data, ensure_ascii=False, indent=2))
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
    _atomic_write(_card_path(sid), json.dumps(card, ensure_ascii=False, indent=2))
    return card


# ------------------------------------------------------------------- turns

_TURN_LOCK = threading.Lock()
_ACTIVE_LOCK = threading.Lock()
_ACTIVE_TURNS: set[tuple[str, str]] = set()


def _turn_path(sid: str) -> Path:
    return TURNS / f"{_safe_sid(sid)}.json"


def _read_turn(sid: str) -> dict | None:
    path = _turn_path(sid)
    if not path.exists():
        return None
    try:
        turn = json.loads(path.read_text())
    except (OSError, json.JSONDecodeError):
        return None
    if not isinstance(turn, dict) or not turn.get("id"):
        return None
    return turn


def _write_turn(sid: str, turn: dict) -> None:
    TURNS.mkdir(parents=True, exist_ok=True)
    _atomic_write(_turn_path(sid), json.dumps(turn, ensure_ascii=False, indent=2))


def get_turn(sid: str) -> dict | None:
    with _TURN_LOCK:
        return _read_turn(sid)


def set_turn(sid: str, turn: dict) -> dict:
    with _TURN_LOCK:
        _write_turn(sid, turn)
    return turn


def _update_turn(sid: str, turn_id: str, only_state: str | None = None,
                 **fields) -> bool:
    """Update a stored turn; False when it was deleted or belongs to another turn."""
    with _TURN_LOCK:
        turn = _read_turn(sid)
        if not turn or turn.get("id") != turn_id:
            return False
        if only_state is not None and turn.get("state") != only_state:
            return False
        turn.update(fields)
        _write_turn(sid, turn)
        return True


def _monitor_turn(sid: str, turn_id: str, user_time,
                  user_id: str | None = None,
                  done: threading.Event | None = None,
                  generation: int | None = None) -> None:
    """Wait for the turn in the background, polling its partial text meanwhile."""
    key = (sid, turn_id)
    if generation is None:
        generation = _page_generation(sid)
    stop_partial = threading.Event()

    def poll_partial() -> None:
        while not stop_partial.wait(PARTIAL_POLL):
            turn = get_turn(sid)
            if not turn or turn.get("id") != turn_id or turn.get("state") != "pending":
                return
            status, response = session_history(sid)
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
                _update_turn(sid, turn_id, only_state="pending", **fields)

    poller = threading.Thread(target=poll_partial, daemon=True)
    poller.start()
    try:
        while True:
            turn = get_turn(sid)
            if not turn or turn.get("id") != turn_id:
                return
            status, response = wait_for_turn(sid)
            if status in (200, 204):
                break
            if status == 504:
                time.sleep(WAIT_RETRY)
                continue
            stop_partial.set()
            _update_turn(sid, turn_id, state="failed",
                         error=_error_text(response, "turn timed out or failed"),
                         partial="", activity=None)
            return
        stop_partial.set()
        status, response = session_history(sid)
        if status != 200:
            _update_turn(sid, turn_id, state="failed",
                         error=_error_text(response, "history failed"),
                         partial="", activity=None)
            return
        raw = response.get("data") if isinstance(response, dict) else []
        answer, failure, answer_time = turn_answer(raw or [], user_time, user_id)
        if failure:
            _update_turn(sid, turn_id, state="failed", error=failure,
                         partial="", activity=None)
            return
        if _update_turn(sid, turn_id, state="done", answer=answer,
                        time=answer_time or 0, error=None, partial="",
                        activity=None):
            # Only record pages while the turn (and its session file) still exists.
            remember_pages(sid, extract_lavish_urls(answer), answer_time,
                           generation)
    except Exception as exc:
        stop_partial.set()
        _update_turn(sid, turn_id, state="failed",
                     error=str(exc) or "turn failed", partial="", activity=None)
    finally:
        stop_partial.set()
        poller.join(timeout=1.0)
        with _ACTIVE_LOCK:
            _ACTIVE_TURNS.discard(key)
        if done is not None:
            done.set()


def start_turn_monitor(sid: str, turn: dict,
                       done: threading.Event | None = None,
                       generation: int | None = None) -> None:
    key = (sid, turn["id"])
    with _ACTIVE_LOCK:
        if key in _ACTIVE_TURNS:
            return
        _ACTIVE_TURNS.add(key)
    if generation is None:
        generation = _page_generation(sid)
    user = turn.get("user") if isinstance(turn.get("user"), dict) else {}
    user_id = turn.get("user_id") if isinstance(turn.get("user_id"), str) else None
    thread = threading.Thread(
        target=_monitor_turn,
        args=(sid, turn["id"], user.get("time"), user_id, done, generation),
        daemon=True,
    )
    thread.start()


# ---------------------------------------------------------------- HTTP

class ThreadingHTTPServer(_ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):
        exc = sys.exc_info()[1]
        if isinstance(exc, (BrokenPipeError, ConnectionResetError, ConnectionAbortedError)):
            return
        super().handle_error(request, client_address)


class Handler(BaseHTTPRequestHandler):
    server_version = "agent-everywhere/0.1"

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

    def _send_turn(self, turn: dict) -> None:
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
            return self._send(200, body)
        if state == "failed":
            return self._send(502, {
                "accepted": False,
                "error": turn.get("error") or "turn failed",
            })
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
        return self._send(202, body)

    def _read(self) -> dict:
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            raise ValueError("invalid Content-Length")
        if length < 0:
            raise ValueError("invalid Content-Length")
        if not length:
            return {}
        try:
            data = json.loads(self.rfile.read(length) or b"{}")
        except (json.JSONDecodeError, UnicodeDecodeError):
            raise ValueError("body must be JSON")
        if not isinstance(data, dict):
            raise ValueError("body must be a JSON object")
        return data

    def log_message(self, fmt, *args):  # stay quiet
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    # -- routes
    def do_GET(self):
        path = urlparse(self.path)
        parts = [p for p in path.path.split("/") if p]

        if parts == ["health"]:
            return self._send(200, {"ok": True, "state": str(STATE), "channels": list(CHANNELS)})

        if parts == ["models"]:
            status, payload = list_models()
            return self._send(status, payload)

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

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "model":
            status, payload = session_model(parts[1])
            return self._send(status, payload)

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

        if len(parts) in (3, 4) and parts[0] == "sessions" and parts[2] in ("turn", "turns"):
            if len(parts) == 4:
                wanted = parts[3]
            else:
                query = parse_qs(path.query)
                wanted = (query.get("turn") or query.get("id") or [None])[0]
            turn = get_turn(parts[1])
            if turn is None or (wanted and turn.get("id") != wanted):
                return self._send(404, {"error": "no turn for session"})
            if turn.get("state") == "pending":
                start_turn_monitor(parts[1], turn)
            return self._send_turn(turn)

        if len(parts) == 4 and parts[0] == "sessions" and parts[2] == "history" and parts[3] == "hash":
            status, response, raw = history_window(parts[1])
            if status != 200:
                return self._send(status, response)
            return self._send(200, {"hash": history_window_hash(raw)})

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "history":
            query = parse_qs(path.query, keep_blank_values=True)
            try:
                limit = int((query.get("limit") or ["50"])[0])
            except ValueError:
                return self._send(400, {"error": "limit must be a number"})
            if limit < 0:
                limit = 0
            if "after" in query:
                after = (query.get("after") or [""])[0]
                fetch_limit = HISTORY_HASH_FETCH if after else HISTORY_HASH_LIMIT
                status, response, raw = history_window(parts[1], fetch_limit)
                if status != 200:
                    return self._send(status, response)
                index = _HistoryHashIndex(raw)
                current = index.window_hash()
                if after and after == current:
                    return self._send(200, {
                        "changed": False,
                        "hash": current,
                        "messages": [],
                    })
                end = None
                if after:
                    end = _find_history_end(
                        raw, after, truncated=len(raw) >= fetch_limit, index=index)
                if end is not None:
                    start = end
                    # Keep a joined assistant answer whole when the cached hash ends mid-answer.
                    if (start < len(raw) and _is_assistant(raw[start])
                            and _is_assistant(raw[end - 1])):
                        while start > 0 and _is_assistant(raw[start - 1]):
                            start -= 1
                    # Return the whole tail: cutting it would skip messages between
                    # the cached prefix and the limit while advancing the hash.
                    tail = chat_turns(raw[start:]) if limit > 0 else []
                    return self._send(200, {
                        "changed": True,
                        "hash": current,
                        "reset": False,
                        "messages": tail,
                    })
                window = _visible_history(
                    raw, limit, truncated=len(raw) >= fetch_limit)
                return self._send(200, {
                    "changed": True,
                    "hash": current,
                    "reset": True,
                    "messages": window,
                })
            if "before" in query:
                before = (query.get("before") or [""])[0] or None
                status, response = history_page(parts[1], limit, before)
                return self._send(status, response)
            status, response = recent_messages(parts[1], limit)
            return self._send(status, response)

        return self._send(404, {"error": "unknown path"})

    def do_POST(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        try:
            data = self._read()
        except ValueError as exc:
            return self._send(400, {"error": str(exc)})

        if parts == ["sessions"]:
            # An empty title lets opencode name the session from the conversation.
            title = (data.get("title") or "").strip()
            status, response = create_session(title, data.get("agent") or "general")
            if status == 200 and isinstance(response, dict):
                new = (response.get("data") or {}).get("id")
                if new:
                    normalized = _stored_title({"title": title})
                    _title_state_set(
                        new, normalized, pending=not normalized,
                        settled=bool(normalized))
                    if data.get("channel"):
                        set_channel(new, {"channel": data["channel"], "device": data.get("device")})
                return self._send(200, {"id": new})
            return self._send(status, response)

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "say":
            sid, text = parts[1], (data.get("text") or "").strip()
            if not text:
                return self._send(400, {"error": "text missing"})
            turn_lock = _session_lock(sid, "turn")
            if not turn_lock.acquire(blocking=False):
                return self._send(409, {
                    "accepted": False,
                    "error": "a turn is already running in this session",
                })
            try:
                page_generation = _page_generation(sid)
                pending = get_turn(sid)
                if pending and pending.get("state") == "pending":
                    return self._send(409, {
                        "accepted": False,
                        "error": "a turn is already running in this session",
                    })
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
                user_id = user.get("id") if isinstance(user.get("id"), str) else None
                user_text = user.get("text")
                if user_text is None:
                    user_text = (user.get("payload") or {}).get("text") or prompt
                _history_cache_invalidate(sid)
                _write_title_from_history(sid)
                user_body = {
                    "text": strip_context_card(user_text),
                    "time": user_time,
                }
                user_page = message_page(user_body["text"])
                if user_page:
                    user_body["page"] = user_page
                remember_pages(sid, extract_lavish_urls(user_body["text"]), user_time,
                               page_generation)
                turn = {
                    "id": uuid.uuid4().hex,
                    "state": "pending",
                    "created": int(time.time()),
                    "user": user_body,
                    "user_id": user_id,
                }
                set_turn(sid, turn)
                done = threading.Event()
                start_turn_monitor(sid, turn, done, page_generation)
                done.wait(TURN_GRACE)
                current = get_turn(sid)
                return self._send_turn(
                    current if current and current.get("id") == turn["id"] else turn)
            finally:
                turn_lock.release()

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "channel":
            return self._send(200, set_channel(parts[1], data))

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "model":
            status, payload = switch_session_model(parts[1], data)
            return self._send(status, payload)

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "page":
            url = data.get("url")
            if not isinstance(url, str) or not is_lavish_url(url.strip()):
                return self._send(400, {"error": "url must be an http(s) Lavish review URL on port 4387"})
            title = data.get("title")
            if title is not None and not isinstance(title, str):
                return self._send(400, {"error": "title must be a string"})
            entry, pages = add_page(parts[1], url.strip(), title)
            return self._send(200, {
                "page": entry["url"],
                "pages": pages,
            })

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "card":
            if not isinstance(data, dict) or not isinstance(data.get("questions"), list):
                return self._send(400, {"error": "card must be an object with a questions list"})
            with _session_lock(parts[1], "card"):
                card = set_card(parts[1], data)
            return self._send(200, card)

        if len(parts) == 3 and parts[0] == "sessions" and parts[2] == "decision":
            sid = parts[1]
            posted = False
            with _session_lock(sid, "card"):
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
                    turn_lock = _session_lock(sid, "turn")
                    if not turn_lock.acquire(blocking=False):
                        return self._send(409, {
                            "accepted": False,
                            "error": "a turn is already running in this session",
                        })
                    try:
                        pending = get_turn(sid)
                        if pending and pending.get("state") == "pending":
                            return self._send(409, {
                                "accepted": False,
                                "error": "a turn is already running in this session",
                            })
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
                        posted = True
                    finally:
                        turn_lock.release()
                if data.get("end"):
                    card["closed"] = True
                    set_card(sid, card)
                _history_cache_invalidate(sid)
            if posted:
                _write_title_from_history(sid)
            return self._send(200, card)

        return self._send(404, {"error": "unknown path"})

    def do_DELETE(self):
        parts = [p for p in urlparse(self.path).path.split("/") if p]
        if len(parts) == 2 and parts[0] == "sessions":
            status, response = delete_session(parts[1])
            _history_cache_invalidate(parts[1])
            _title_state_forget(parts[1])
            for path in (_meta_path(parts[1]), _card_path(parts[1]), _turn_path(parts[1])):
                try:
                    path.unlink(missing_ok=True)
                except OSError:
                    pass
            _delete_pages(parts[1])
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
