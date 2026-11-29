import importlib.util
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

WURZEL = Path(__file__).resolve().parents[1]


def _lade_bridge(zustand: Path):
    os.environ["AGENT_EVERYWHERE_STATE"] = str(zustand)
    spec = importlib.util.spec_from_file_location("bridge", WURZEL / "pi" / "bridge.py")
    modul = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(modul)
    return modul


class KanalprofilTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _lade_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def test_kanal_wird_gespeichert_und_gelesen(self):
        self.bridge.kanal_setzen("ses_probe", {"kanal": "auto"})
        profil = self.bridge.kanal_von("ses_probe")
        self.assertEqual(profil["kanal"], "auto")
        self.assertEqual(profil["ausgaben"], ["lautsprecher"])

    def test_unbekannter_kanal_faellt_auf_handy_zurueck(self):
        profil = self.bridge.kanal_setzen("ses_probe", {"kanal": "gibtsnicht"})
        self.assertEqual(profil["kanal"], "handy")

    def test_kontextkarte_enthaelt_regeln(self):
        self.bridge.kanal_setzen("ses_probe", {"kanal": "auto"})
        karte = self.bridge.kontextkarte("ses_probe")
        self.assertIn("Kanal: auto", karte)
        self.assertIn("hoechstens zwei Saetze", karte)

    def test_ohne_profil_keine_karte(self):
        self.assertEqual(self.bridge.kontextkarte("ses_unbekannt"), "")

    def test_eingaben_ueberschreibbar(self):
        profil = self.bridge.kanal_setzen("ses_probe", {"kanal": "notebook", "eingaben": ["mikrofon"]})
        self.assertEqual(profil["eingaben"], ["mikrofon"])


class WissenTest(unittest.TestCase):
    def test_suche_findet_projektwissen(self):
        spec = importlib.util.spec_from_file_location("wissen_mcp", WURZEL / "wissen" / "mcp" / "server.py")
        modul = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(modul)
        treffer = modul.suchen("Kontextkarte", 3)
        self.assertTrue(treffer)
        self.assertIn("wissen", treffer[0]["pfad"])

    def test_werkzeug_liste(self):
        spec = importlib.util.spec_from_file_location("wissen_mcp2", WURZEL / "wissen" / "mcp" / "server.py")
        modul = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(modul)
        antwort = modul.beantworten({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        namen = [t["name"] for t in antwort["result"]["tools"]]
        self.assertEqual(namen, ["wissen_suchen", "wissen_lesen"])


if __name__ == "__main__":
    unittest.main()
