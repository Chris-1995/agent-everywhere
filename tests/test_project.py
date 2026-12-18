import gzip
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
import unittest.mock
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def _load_bridge(state: Path):
    os.environ["AGENT_EVERYWHERE_STATE"] = str(state)
    spec = importlib.util.spec_from_file_location("bridge", ROOT / "bridge.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ChannelProfileTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def test_channel_is_stored_and_read(self):
        self.bridge.set_channel("ses_probe", {"channel": "car"})
        profile = self.bridge.get_channel("ses_probe")
        self.assertEqual(profile["channel"], "car")
        self.assertEqual(profile["outputs"], ["speaker"])

    def test_unknown_channel_falls_back_to_phone(self):
        profile = self.bridge.set_channel("ses_probe", {"channel": "does-not-exist"})
        self.assertEqual(profile["channel"], "phone")

    def test_context_card_contains_rules(self):
        self.bridge.set_channel("ses_probe", {"channel": "car"})
        card = self.bridge.context_card("ses_probe")
        self.assertIn("channel: car", card)
        self.assertIn("at most two sentences", card)

    def test_no_profile_no_card(self):
        self.assertEqual(self.bridge.context_card("ses_unknown"), "")

    def test_inputs_overridable(self):
        profile = self.bridge.set_channel(
            "ses_probe", {"channel": "notebook", "inputs": ["microphone"]})
        self.assertEqual(profile["inputs"], ["microphone"])


class ApiStatusTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def _fake_cli(self, stdout: str, stderr: str, returncode: int):
        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, returncode, stdout, stderr)
        self.bridge.subprocess.run = run

    def test_404_from_stderr(self):
        self._fake_cli(
            '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
            "HTTP 404 Not Found\n",
            1,
        )
        status, body = self.bridge.send_sentence("ses_x", "hello")
        self.assertEqual(status, 404)
        self.assertEqual(body["_tag"], "SessionNotFoundError")

    def test_200_from_stdout(self):
        self._fake_cli('{"data":{"id":"ses_x"}}', "", 0)
        status, body = self.bridge.create_session("probe")
        self.assertEqual(status, 200)
        self.assertEqual(body["data"]["id"], "ses_x")


class BridgeHttpTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

        class QuietHandler(self.bridge.Handler):
            def log_message(self, fmt, *args):
                pass

        self.server = self.bridge.ThreadingHTTPServer(("127.0.0.1", 0), QuietHandler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def _get(self, path: str):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}{path}") as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def test_history_returns_turns_oldest_first(self):
        history = {"data": [
            {"id": "msg_u", "type": "user", "text": "hello", "time": {"created": 1000}},
            {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
             "content": [
                 {"type": "reasoning", "text": "thinking"},
                 {"type": "tool", "text": "tool output"},
                 {"type": "text", "text": "Hi "},
                 {"type": "text", "text": "there"},
             ]},
        ]}
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history")
        self.assertEqual(code, 200)
        self.assertEqual(body, {"messages": [
            {"role": "user", "text": "hello", "time": 1000},
            {"role": "assistant", "text": "Hi there", "time": 2000},
        ]})
        self.assertEqual(seen[-1][-1], "/api/session/ses_x/message?order=asc&limit=50")

    def test_history_unknown_session_returns_non_200(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 1,
                '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
                "HTTP 404 Not Found\n",
            )

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=5")
        self.assertEqual(code, 404)
        self.assertEqual(body["_tag"], "SessionNotFoundError")
        self.assertEqual(seen[-1][-1], "/api/session/ses_x/message?order=asc&limit=5")

    def test_missing_session_returns_non_200(self):
        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 1,
                '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
                "HTTP 404 Not Found\n",
            )
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}/sessions/ses_x/say",
            data=json.dumps({"text": "hello"}).encode(),
            method="POST",
        )
        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            with self.assertRaises(urllib.error.HTTPError) as caught:
                urllib.request.urlopen(req)
        self.assertEqual(caught.exception.code, 404)

    def _post_json(self, path, body):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}",
            data=json.dumps(body).encode(),
            method="POST",
        )
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _get_card(self, sid: str, accept_encoding: str | None = None):
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/sessions/{sid}/card")
        if accept_encoding is not None:
            req.add_header("Accept-Encoding", accept_encoding)
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, res.headers, res.read()
        except urllib.error.HTTPError as e:
            return e.code, e.headers, e.read()

    CARD = {
        "title": "Nightly run",
        "subtitle": "Yesterday",
        "questions": [{
            "id": "q1",
            "label": "Which run?",
            "recommended": "a",
            "options": [
                {"id": "a", "label": "Last night", "hint": "00:30"},
                {"id": "b", "label": "Previous"},
            ],
        }],
    }

    def test_card_round_trip(self):
        code, stored = self._post_json("/sessions/ses_x/card", self.CARD)
        self.assertEqual(code, 200)
        self.assertEqual(stored, self.CARD)
        code, headers, raw = self._get_card("ses_x")
        self.assertEqual(code, 200)
        self.assertIsNone(headers.get("Content-Encoding"))
        card = json.loads(raw)
        self.assertEqual(card, self.CARD)
        self.assertEqual(card["questions"][0]["id"], "q1")
        self.assertEqual([o["id"] for o in card["questions"][0]["options"]], ["a", "b"])

    def test_card_returns_gzip_when_asked(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        code, headers, raw = self._get_card("ses_x", "gzip")
        self.assertEqual(code, 200)
        self.assertEqual(headers.get("Content-Encoding"), "gzip")
        self.assertEqual(json.loads(gzip.decompress(raw)), self.CARD)

    def test_missing_card_returns_404(self):
        code, _, _ = self._get_card("ses_none")
        self.assertEqual(code, 404)

    def test_malformed_card_returns_400(self):
        code, _ = self._post_json("/sessions/ses_x/card", {"title": "no questions"})
        self.assertEqual(code, 400)
        code, _ = self._post_json("/sessions/ses_x/card", {"questions": "not a list"})
        self.assertEqual(code, 400)
        code, _ = self._post_json("/sessions/ses_x/card", ["not", "an", "object"])
        self.assertEqual(code, 400)

    def test_card_survives_bridge_restart(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        reloaded = _load_bridge(Path(self.tmp.name))
        self.assertEqual(reloaded.get_card("ses_x"), self.CARD)


class KnowledgeSearchTest(unittest.TestCase):
    def _server(self, name: str):
        spec = importlib.util.spec_from_file_location(
            name, ROOT / "tools" / "mcp" / "server.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def test_search_finds_project_docs(self):
        module = self._server("knowledge_mcp")
        hits = module.search("context card", 3)
        self.assertTrue(hits)
        self.assertIn("docs", hits[0]["path"])

    def test_tool_list(self):
        module = self._server("knowledge_mcp2")
        answer = module.answer({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        names = [t["name"] for t in answer["result"]["tools"]]
        self.assertEqual(names, ["search_knowledge", "read_knowledge"])


if __name__ == "__main__":
    unittest.main()
