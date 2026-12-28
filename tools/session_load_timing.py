#!/usr/bin/env python3
"""Reproducible timing harness for the session list load through bridge.py.

Runs the real bridge HTTP handler against a mocked opencode CLI whose calls cost
a fixed delay, then measures:

- legacy: GET /sessions?limit=N followed by N serial GET /sessions/<id>/history
  (through the current bridge, so with `--blank-titles` the list derives titles
  concurrently first; it is not the old serial title path)
- aggregate: GET /sessions?limit=N&history=K cold, then warm from the cache
- two-phase: GET /sessions?limit=N for the rows, then the aggregate request for
  all previews, as the phone does to show rows before previews finish

`--blank-titles` uses sessions whose opencode title is empty, so derived titles
are fetched too.
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import subprocess
import tempfile
import threading
import time
import unittest.mock
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def _load_bridge(state: Path):
    os.environ["AGENT_EVERYWHERE_STATE"] = str(state)
    spec = importlib.util.spec_from_file_location("bridge_timing", ROOT / "bridge.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _fake_opencode(sessions: int, latency: float, messages: int,
                   blank_titles: bool = False):
    calls: list[str] = []

    def run(cmd, **kwargs):
        time.sleep(latency)
        path = cmd[3]
        calls.append(path)
        if path == "/api/session/active":
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {}}), "")
        if path.startswith("/api/session?parentID="):
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")
        if path.split("?")[0] == "/api/session":
            data = [
                {
                    "id": f"ses_{index}",
                    "title": "" if blank_titles else f"Session {index}",
                    "agent": "general",
                    "time": {"updated": 1000 - index},
                }
                for index in range(sessions)
            ]
            if sessions:
                data.append({
                    "id": "ses_0_child",
                    "title": "Child 0",
                    "agent": "factory",
                    "parentID": "ses_0",
                    "time": {"updated": 0, "busy": 10, "idle": 1},
                })
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": data}), "")
        if cmd[2] == "GET" and path.startswith("/api/session/") and path.count("/") == 3:
            sid = path.split("/")[3]
            title = "" if blank_titles else f"Session {sid}"
            return subprocess.CompletedProcess(cmd, 0, json.dumps({
                "data": {"id": sid, "title": title, "agent": "general",
                         "time": {"updated": 1000}}},
            ), "")
        if cmd[2] == "PATCH" and path.startswith("/api/session/"):
            sid = path.split("/")[3]
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {"id": sid, "title": "Plan " + sid}}), "")
        if "/message?" in path:
            sid = path.split("/")[3]
            data_messages = []
            for number in range(messages):
                if number % 2 == 0:
                    text = f"Plan {sid}" if blank_titles else f"question {sid} {number}"
                    data_messages.append({
                        "type": "user",
                        "text": text,
                        "time": {"created": 100 + number},
                    })
                else:
                    data_messages.append({
                        "type": "assistant",
                        "time": {"created": 100 + number},
                        "content": [{"type": "text", "text": f"{sid} {number}"}],
                    })
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": data_messages}), "")
        raise AssertionError(f"unexpected opencode call: {path}")

    run.calls = calls
    return run


def _get(port: int, path: str) -> tuple[float, dict]:
    start = time.perf_counter()
    with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}") as response:
        body = json.loads(response.read())
    return time.perf_counter() - start, body


def _clear_caches(bridge) -> None:
    with bridge._HISTORY_CACHE_LOCK:
        bridge._HISTORY_CACHE.clear()
        bridge._TITLE_CACHE.clear()
        bridge._TITLE_STATE.clear()
    bridge._session_snapshot_clear()


def benchmark(sessions: int = 10, latency: float = 0.47, messages: int = 5,
              blank_titles: bool = False) -> dict[str, float]:
    with tempfile.TemporaryDirectory() as tmp:
        module = _load_bridge(Path(tmp))
        bridge = module.Bridge(Path(tmp))

        class QuietHandler(module.Handler):
            def log_message(self, fmt, *args):
                pass

        server = module.ThreadingHTTPServer(
            ("127.0.0.1", 0), QuietHandler, bridge=bridge)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            fake = _fake_opencode(sessions, latency, messages, blank_titles)
            with unittest.mock.patch.object(
                module.subprocess, "run", side_effect=fake,
            ):
                legacy_start = time.perf_counter()
                _, listing = _get(port, f"/sessions?limit={sessions}")
                for session in listing["sessions"]:
                    _get(port, f"/sessions/{session['id']}/history?limit={messages}")
                legacy = time.perf_counter() - legacy_start

                _clear_caches(bridge)
                cold, body = _get(port, f"/sessions?limit={sessions}&history={messages}")
                if any(len(session["messages"]) != messages for session in body["sessions"]):
                    raise AssertionError("aggregate response is missing previews")
                if blank_titles and any(not session["title"] for session in body["sessions"]):
                    raise AssertionError("aggregate response is missing derived titles")
                warm, _ = _get(port, f"/sessions?limit={sessions}&history={messages}")

                _clear_caches(bridge)
                two_phase_start_index = len(fake.calls)
                two_phase_start = time.perf_counter()
                _get(port, f"/sessions?limit={sessions}")
                _, body = _get(
                    port, f"/sessions?limit={sessions}&history={messages}")
                two_phase = time.perf_counter() - two_phase_start
                if any(len(session["messages"]) != messages for session in body["sessions"]):
                    raise AssertionError("two-phase response is missing previews")
                two_phase_calls = fake.calls[two_phase_start_index:]
                two_phase_list_calls = sum(
                    1 for path in two_phase_calls
                    if path.split("?")[0] == "/api/session"
                    and "parentID=" not in path
                )
                active_calls = sum(
                    1 for path in fake.calls if path == "/api/session/active")
        finally:
            server.shutdown()
            server.server_close()
        return {
            "legacy": legacy,
            "cold": cold,
            "warm": warm,
            "two_phase": two_phase,
            "two_phase_list_calls": two_phase_list_calls,
            "active_calls": active_calls,
        }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sessions", type=int, default=10)
    parser.add_argument("--latency", type=float, default=0.47)
    parser.add_argument("--messages", type=int, default=5)
    parser.add_argument("--blank-titles", action="store_true")
    args = parser.parse_args()
    result = benchmark(args.sessions, args.latency, args.messages, args.blank_titles)
    print(f"{args.sessions} sessions, {args.messages} previews, "
          f"{args.latency:.2f} s per opencode call, "
          f"{'blank' if args.blank_titles else 'preset'} titles")
    print(f"serial histories (list + one /history per session): {result['legacy']:.2f} s")
    print(f"aggregate cold:                              {result['cold']:.2f} s")
    print(f"aggregate warm:                              {result['warm']:.2f} s")
    print(f"two-phase cold (list + aggregate):           {result['two_phase']:.2f} s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
