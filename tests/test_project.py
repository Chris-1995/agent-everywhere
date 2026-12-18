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
