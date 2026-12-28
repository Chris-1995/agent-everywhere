#!/usr/bin/env python3
"""Loopback fake bridge for the Android Auto E2E run.

The car app is pointed at http://127.0.0.1:8765 through the debug-only
`ae_debug_bridge_url` global setting and `adb reverse`. Responses come from the
shared wire fixtures in `fixtures/bridge/`; requests are printed and appended to
a log file so the E2E run can assert that the car screen loaded sessions from
the bridge.
"""
from __future__ import annotations

import argparse
import json
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from pathlib import Path
from urllib.parse import parse_qs, urlparse

FIXTURES_DIR = Path(__file__).resolve().parents[2] / "fixtures" / "bridge"
FIXTURE_FILES = ("models.json", "session-with-pages.json", "reply.json")


def _load_fixture(name: str) -> dict:
    return json.loads((FIXTURES_DIR / name).read_text(encoding="utf-8"))


FIXTURES = {name: _load_fixture(name) for name in FIXTURE_FILES}
MODELS = FIXTURES["models.json"]
REPLY = FIXTURES["reply.json"]

# Eight sessions for the car E2E (#168): more than one host page, with a server-only
# session (ses_car_8) that the Add Existing picker finds and adds to the local list.
SESSIONS = [
    {
        "id": "ses_car_1",
        "title": "Road trip notes",
        "kind": "general",
        "updated": 1_700_000_700_000,
        "messages": [
            {"role": "user", "text": "Pack the charger", "time": 1_700_000_700_000},
            {"role": "assistant", "text": "Charger is on the list.", "time": 1_700_000_701_000},
        ],
    },
    {
        "id": "ses_car_2",
        "title": "Build status",
        "kind": "work",
        "updated": 1_700_000_600_000,
        "messages": [
            {"role": "assistant", "text": "Pipeline is green.", "time": 1_700_000_601_000},
        ],
    },
    {
        "id": "ses_car_3",
        "title": "Decide the route",
        "kind": "decision",
        "updated": 1_700_000_500_000,
        "messages": [
            {"role": "assistant", "text": "Which route should we take?", "time": 1_700_000_501_000},
        ],
    },
    {
        "id": "ses_car_4",
        "title": "Garden plan",
        "kind": "general",
        "updated": 1_700_000_400_000,
        "messages": [
            {"role": "assistant", "text": "Beans and tomatoes first.", "time": 1_700_000_401_000},
        ],
    },
    {
        "id": "ses_car_5",
        "title": "Nightly run",
        "kind": "work",
        "updated": 1_700_000_300_000,
        "messages": [
            {"role": "assistant", "text": "All tests pass.", "time": 1_700_000_301_000},
        ],
    },
    {
        "id": "ses_car_6",
        "title": "Invoice review",
        "kind": "general",
        "updated": 1_700_000_200_000,
        "messages": [
            {"role": "assistant", "text": "The totals match.", "time": 1_700_000_201_000},
        ],
    },
    {
        "id": "ses_car_7",
        "title": "Letter drafts",
        "kind": "general",
        "updated": 1_700_000_100_000,
        "messages": [
            {"role": "assistant", "text": "Draft is ready.", "time": 1_700_000_101_000},
        ],
    },
    {
        "id": "ses_car_8",
        "title": "Tire check",
        "kind": "work",
        "updated": 1_700_000_050_000,
        "messages": [
            {"role": "assistant", "text": "Pressure looks fine.", "time": 1_700_000_051_000},
        ],
    },
]


class Handler(BaseHTTPRequestHandler):
    server_version = "CarFakeBridge/1.0"
    log_file = None

    def log_message(self, fmt: str, *args) -> None:  # noqa: A003
        return

    def _record(self, method: str, target: str, body: bytes = b"") -> None:
        line = f"{time.strftime('%H:%M:%S')} {method} {target}"
        if body:
            line += f" body={body.decode('utf-8', 'replace')}"
        print(line, flush=True)
        if self.log_file:
            self.log_file.write(line + "\n")
            self.log_file.flush()

    def _send(self, code: int, payload: object) -> None:
        data = json.dumps(payload).encode("utf-8") if not isinstance(payload, bytes) else payload
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:  # noqa: N802
        self._record("GET", self.path)
        parsed = urlparse(self.path)
        query = parse_qs(parsed.query)
        if parsed.path in ("/health", "/"):
            self._send(200, {"ok": True})
            return
        if parsed.path == "/models":
            self._send(200, MODELS)
            return
        if parsed.path == "/sessions":
            limit = int((query.get("limit") or [str(len(SESSIONS))])[0])
            history_limit = int((query.get("history") or ["0"])[0])
            sessions = []
            for session in SESSIONS[: max(limit, 0)]:
                item = dict(session)
                if history_limit > 0:
                    item["messages"] = session.get("messages", [])[-history_limit:]
                else:
                    item.pop("messages", None)
                sessions.append(item)
            self._send(200, {"sessions": sessions})
            return
        if parsed.path.startswith("/sessions/") and parsed.path.endswith("/history"):
            session_id = parsed.path.split("/")[2]
            session = next((s for s in SESSIONS if s["id"] == session_id), None)
            if session is None:
                self._send(404, {"error": "Unknown session"})
            else:
                self._send(200, {"messages": session.get("messages", [])})
            return
        if parsed.path.startswith("/sessions/") and parsed.path.endswith("/history/hash"):
            self._send(200, {"hash": "fakehash"})
            return
        self._send(404, {"error": "Not found"})

    def do_POST(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length) if length else b""
        self._record("POST", self.path, body)
        parsed = urlparse(self.path)
        if parsed.path == "/sessions":
            self._send(200, {"id": "ses_car_created"})
            return
        if parsed.path.startswith("/sessions/") and parsed.path.endswith("/channel"):
            self._send(200, {"channel": "car"})
            return
        if parsed.path.startswith("/sessions/") and parsed.path.endswith("/say"):
            session_id = parsed.path.split("/")[2]
            session = next((s for s in SESSIONS if s["id"] == session_id), None)
            if session is None:
                self._send(404, {"error": "Unknown session"})
                return
            text = json.loads(body or b"{}").get("text", "")
            now = int(time.time() * 1000)
            reply = dict(REPLY)
            answer = reply["answer"]
            session["messages"].append({"role": "user", "text": text, "time": now})
            session["messages"].append({"role": "assistant", "text": answer, "time": now + 1})
            reply["time"] = now + 1
            reply["user"] = dict(reply.get("user", {}))
            reply["user"]["text"] = text
            reply["user"]["time"] = now
            self._send(200, reply)
            return
        self._send(404, {"error": "Not found"})

    def do_DELETE(self) -> None:  # noqa: N802
        self._record("DELETE", self.path)
        self._send(405, {"error": "Deletes are not allowed"})


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--log", default="build/outputs/car-e2e/fake-bridge-requests.log")
    args = parser.parse_args()
    log_path = args.log
    try:
        fh = open(log_path, "a", encoding="utf-8")
    except OSError:
        fh = None
    Handler.log_file = fh
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    print(f"fake bridge listening on 127.0.0.1:{args.port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        if fh:
            fh.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
