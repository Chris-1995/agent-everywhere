#!/usr/bin/env python3
"""Reproducible timing harness for the session list load through bridge.py.

Runs the real bridge HTTP handler against a mocked opencode CLI whose calls cost
a fixed delay, then measures:

- legacy: GET /sessions?limit=N followed by N serial GET /sessions/<id>/history
- aggregate: GET /sessions?limit=N&history=K cold, then warm from the cache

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
    def run(cmd, **kwargs):
        time.sleep(latency)
        path = cmd[3]
        if path == "/api/session":
            data = {"data": [
                {
                    "id": f"ses_{index}",
                    "title": "" if blank_titles else f"Session {index}",
                    "agent": "general",
                    "time": {"updated": 1000 - index},
                }
                for index in range(sessions)
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(data), "")
        if "/message?" in path:
            sid = path.split("/")[3]
            if blank_titles:
                data = {"data": [
                    {
                        "type": "user",
                        "text": f"Plan {sid}",
                        "time": {"created": 100},
                    },
                ] + [
                    {
                        "type": "assistant",
                        "time": {"created": 200 + number},
                        "content": [{"type": "text", "text": f"{sid} {number}"}],
                    }
                    for number in range(messages - 1)
                ]}
            else:
                data = {"data": [
                    {
                        "type": "assistant",
                        "time": {"created": 200 + number},
                        "content": [{"type": "text", "text": f"{sid} {number}"}],
                    }
                    for number in range(messages)
                ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(data), "")
        raise AssertionError(f"unexpected opencode call: {path}")
    return run


def _get(port: int, path: str) -> tuple[float, dict]:
    start = time.perf_counter()
    with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}") as response:
        body = json.loads(response.read())
    return time.perf_counter() - start, body


def benchmark(sessions: int = 10, latency: float = 0.47, messages: int = 5,
              blank_titles: bool = False) -> dict[str, float]:
    with tempfile.TemporaryDirectory() as tmp:
        bridge = _load_bridge(Path(tmp))

        class QuietHandler(bridge.Handler):
            def log_message(self, fmt, *args):
                pass

        server = bridge.ThreadingHTTPServer(("127.0.0.1", 0), QuietHandler)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            with unittest.mock.patch.object(
                bridge.subprocess, "run",
                side_effect=_fake_opencode(sessions, latency, messages, blank_titles),
            ):
                legacy_start = time.perf_counter()
                _, listing = _get(port, f"/sessions?limit={sessions}")
                for session in listing["sessions"]:
                    _get(port, f"/sessions/{session['id']}/history?limit={messages}")
                legacy = time.perf_counter() - legacy_start

                cold, body = _get(port, f"/sessions?limit={sessions}&history={messages}")
                if any(len(session["messages"]) != messages for session in body["sessions"]):
                    raise AssertionError("aggregate response is missing previews")
                if blank_titles and any(not session["title"] for session in body["sessions"]):
                    raise AssertionError("aggregate response is missing derived titles")
                warm, _ = _get(port, f"/sessions?limit={sessions}&history={messages}")
        finally:
            server.shutdown()
            server.server_close()
        return {"legacy": legacy, "cold": cold, "warm": warm}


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
    print(f"legacy serial:  {result['legacy']:.2f} s")
    print(f"aggregate cold: {result['cold']:.2f} s")
    print(f"aggregate warm: {result['warm']:.2f} s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
