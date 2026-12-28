import importlib.util
import json
import threading
import unittest
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "fixtures" / "bridge"
CAR_FAKE = ROOT / ".github" / "scripts" / "car-fake-bridge.py"
PHONE_FAKE = ROOT / "app" / "src" / "androidTest" / "kotlin" / "de" / "hohlbein" / "agenteverywhere" / "FakeBridgeServer.kt"


def _load_car_fake():
    spec = importlib.util.spec_from_file_location("car_fake_bridge", CAR_FAKE)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class CarFakeBridgeFixtureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.module = _load_car_fake()
        cls.module.Handler.log_file = None
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), cls.module.Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=5)

    def _get(self, path: str):
        with urllib.request.urlopen(self.base + path) as response:
            return json.loads(response.read().decode("utf-8"))

    def _fixture(self, name: str):
        return json.loads((FIXTURES / name).read_text(encoding="utf-8"))

    def test_sessions_serve_car_e2e_set(self):
        payload = self._get("/sessions?limit=10&history=1")
        ids = [item["id"] for item in payload["sessions"]]
        # The car E2E needs >6 sessions and a server-only "Tire check" session.
        self.assertEqual(ids, [f"ses_car_{n}" for n in range(1, 9)])
        self.assertEqual(payload["sessions"][0]["title"], "Road trip notes")
        self.assertEqual(len(payload["sessions"][0]["messages"]), 1)
        payload_without_history = self._get("/sessions?limit=10")
        self.assertTrue(all("messages" not in item
                            for item in payload_without_history["sessions"]))

    def test_history_returns_session_messages(self):
        payload = self._get("/sessions/ses_car_1/history")
        self.assertEqual(payload["messages"][0]["text"], "Pack the charger")
        self.assertEqual(payload["messages"][-1]["text"], "Charger is on the list.")

    def test_models_come_from_the_shared_fixture(self):
        self.assertEqual(self._get("/models"), self._fixture("models.json"))

    def test_both_fakes_load_the_same_fixture_files(self):
        self.assertEqual(
            self.module.FIXTURE_FILES,
            ("models.json", "session-with-pages.json", "reply.json"),
        )
        source = PHONE_FAKE.read_text(encoding="utf-8")
        for name in self.module.FIXTURE_FILES:
            self.assertIn(f'"{name}"', source)
        gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("../fixtures/bridge", gradle)


if __name__ == "__main__":
    unittest.main()
