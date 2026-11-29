#!/usr/bin/env python3
"""Brücke zwischen der Sprach-App und dem laufenden opencode-Dienst.

Die App redet nur mit diesem Dienst. Er kennt die Sitzungen, hält je Sitzung
das Kanalprofil und reicht Sätze an opencode weiter. Ton und Sprache kommen
später dazu (siehe README).

Warum Unterprozesse statt HTTP: `opencode api` bringt die Anmeldung am Dienst
mit. Der Aufruf kostet rund 0,5 s, ein neuer Agentenprozess kostet 40 s. Für
eine Sprachrunde ist das der Unterschied zwischen brauchbar und unbrauchbar.

Start:  python3 bridge.py [--port 8787] [--host 127.0.0.1]
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

STATE = Path(os.environ.get("AGENT_EVERYWHERE_STATE", Path.home() / ".local/share/agent-everywhere"))
META = STATE / "meta"
OPENCODE = os.environ.get("OPENCODE_BIN", "opencode")
TIMEOUT = 30

KANAELE = {
    "notebook": {
        "label": "Notebook, Laufband",
        "eingaben": ["mikrofon", "kamera"],
        "ausgaben": ["lautsprecher", "bildschirm"],
        "regeln": ["laenger erklaeren erlaubt", "Details auf den Bildschirm", "Gesten mitdeuten"],
    },
    "handy": {
        "label": "Handy, unterwegs",
        "eingaben": ["mikrofon"],
        "ausgaben": ["lautsprecher", "bildschirm:klein"],
        "regeln": ["kurz halten", "eine Sache nach der anderen", "Rueckfrage statt Vermutung"],
    },
    "auto": {
        "label": "Auto, Freisprechen",
        "eingaben": ["mikrofon:schmalband"],
        "ausgaben": ["lautsprecher"],
        "regeln": ["hoechstens zwei Saetze", "keine Listen, keine Tabellen", "Rueckfrage nur wenn noetig"],
    },
}


# ---------------------------------------------------------------- opencode

def _api(*args: str, body: dict | None = None) -> tuple[int, dict | list | str]:
    """Ein Aufruf gegen den laufenden Dienst über `opencode api`."""
    cmd = [OPENCODE, "api", *args]
    if body is not None:
        cmd += ["-d", json.dumps(body)]
    try:
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=TIMEOUT)
    except subprocess.TimeoutExpired:
        return 504, {"error": "opencode antwortet nicht"}
    raw = out.stdout.strip()
    status = 200
    if raw.startswith("HTTP "):
        first, _, rest = raw.partition("\n")
        try:
            status = int(first.split()[1])
        except (IndexError, ValueError):
            status = 500
        raw = rest.strip()
    try:
        return status, json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        return status, raw


def sitzungen(limit: int = 20) -> list[dict]:
    status, data = _api("GET", "/api/session")
    if status != 200 or not isinstance(data, dict):
        return []
    roh = data.get("data") or []
    roh.sort(key=lambda s: (s.get("time") or {}).get("updated") or 0, reverse=True)
    liste = []
    for s in roh[:limit]:
        zeit = s.get("time") or {}
        liste.append({
            "id": s.get("id"),
            "titel": s.get("title") or "(ohne Titel)",
            "agent": s.get("agent"),
            "aktualisiert": zeit.get("updated"),
            "kanal": kanal_von(s.get("id", "")).get("kanal"),
        })
    return liste


def sitzung_anlegen(titel: str, agent: str = "general") -> tuple[int, dict]:
    return _api("POST", "/api/session", body={"title": titel, "agent": agent})


def satz_schicken(sid: str, text: str) -> tuple[int, dict]:
    return _api("POST", f"/api/session/{sid}/prompt", body={"text": text})


def sitzung_loeschen(sid: str) -> tuple[int, dict]:
    return _api("DELETE", f"/api/session/{sid}")


# ------------------------------------------------------------ Kanalprofil

def _meta_pfad(sid: str) -> Path:
    sicher = "".join(c for c in sid if c.isalnum() or c in "_-")
    return META / f"{sicher}.json"


def kanal_von(sid: str) -> dict:
    pfad = _meta_pfad(sid)
    if pfad.exists():
        try:
            return json.loads(pfad.read_text())
        except json.JSONDecodeError:
            pass
    return {}


def kanal_setzen(sid: str, profil: dict) -> dict:
    name = profil.get("kanal") or "handy"
    if name not in KANAELE:
        name = "handy"
    vorgabe = dict(KANAELE[name])
    eingaben = profil.get("eingaben")
    if isinstance(eingaben, list):
        vorgabe["eingaben"] = [e for e in eingaben if isinstance(e, str)]
    daten = {
        "kanal": name,
        "label": vorgabe["label"],
        "eingaben": vorgabe["eingaben"],
        "ausgaben": vorgabe["ausgaben"],
        "regeln": vorgabe["regeln"],
        "geraet": profil.get("geraet") or "",
        "merkmal": profil.get("merkmal") or "",
        "geaendert": int(time.time()),
    }
    META.mkdir(parents=True, exist_ok=True)
    _meta_pfad(sid).write_text(json.dumps(daten, ensure_ascii=False, indent=2))
    return daten


def kontextkarte(sid: str) -> str:
    """Kompakte Karte, die jedem Satz vorangestellt wird."""
    k = kanal_von(sid)
    if not k:
        return ""
    teile = [
        f"Kanal: {k['kanal']}",
        f"Eingaben: {', '.join(k['eingaben'])}",
        f"Ausgaben: {', '.join(k['ausgaben'])}",
    ]
    if k.get("geraet"):
        teile.append(f"Gerät: {k['geraet']}")
    if k.get("merkmal"):
        teile.append(f"Merkmal: {k['merkmal']}")
    teile.append("Regeln: " + "; ".join(k["regeln"]))
    return "[Kontextkarte " + " | ".join(teile) + "]"


# ---------------------------------------------------------------- HTTP

class Handler(BaseHTTPRequestHandler):
    server_version = "agent-everywhere/0.1"

    def _sende(self, code: int, daten) -> None:
        roh = daten if isinstance(daten, bytes) else json.dumps(
            daten, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(roh)))
        self.end_headers()
        self.wfile.write(roh)

    def _lese(self) -> dict:
        laenge = int(self.headers.get("Content-Length") or 0)
        if not laenge:
            return {}
        try:
            return json.loads(self.rfile.read(laenge) or b"{}")
        except json.JSONDecodeError:
            return {}

    def log_message(self, fmt, *args):  # ruhig bleiben
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    # -- Routen
    def do_GET(self):
        pfad = urlparse(self.path)
        teile = [t for t in pfad.path.split("/") if t]

        if teile == ["health"]:
            return self._sende(200, {"ok": True, "state": str(STATE), "kanaele": list(KANAELE)})

        if teile == ["sessions"]:
            limit = int((parse_qs(pfad.query).get("limit") or ["20"])[0])
            return self._sende(200, {"sitzungen": sitzungen(limit)})

        if len(teile) == 3 and teile[0] == "sessions" and teile[2] == "kanal":
            return self._sende(200, kanal_von(teile[1]) or {"kanal": None})

        return self._sende(404, {"error": "unbekannter Pfad"})

    def do_POST(self):
        teile = [t for t in urlparse(self.path).path.split("/") if t]
        daten = self._lese()

        if teile == ["sessions"]:
            titel = (daten.get("titel") or "").strip() or "Sprachsitzung"
            status, antwort = sitzung_anlegen(titel, daten.get("agent") or "general")
            if status == 200 and isinstance(antwort, dict):
                neu = (antwort.get("data") or {}).get("id")
                if neu and daten.get("kanal"):
                    kanal_setzen(neu, {"kanal": daten["kanal"], "geraet": daten.get("geraet")})
                return self._sende(200, {"id": neu})
            return self._sende(status, antwort)

        if len(teile) == 3 and teile[0] == "sessions" and teile[2] == "say":
            sid, text = teile[1], (daten.get("text") or "").strip()
            if not text:
                return self._sende(400, {"error": "text fehlt"})
            karte = kontextkarte(sid)
            status, antwort = satz_schicken(sid, f"{karte}\n\n{text}" if karte else text)
            return self._sende(status if status in (200, 201) else status,
                               {"angenommen": status in (200, 201), "antwort": antwort})

        if len(teile) == 3 and teile[0] == "sessions" and teile[2] == "kanal":
            return self._sende(200, kanal_setzen(teile[1], daten))

        return self._sende(404, {"error": "unbekannter Pfad"})

    def do_DELETE(self):
        teile = [t for t in urlparse(self.path).path.split("/") if t]
        if len(teile) == 2 and teile[0] == "sessions":
            status, antwort = sitzung_loeschen(teile[1])
            try:
                _meta_pfad(teile[1]).unlink(missing_ok=True)
            except OSError:
                pass
            return self._sende(200 if status < 400 else status, {"geloescht": status < 400})
        return self._sende(404, {"error": "unbekannter Pfad"})


def main() -> int:
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8787)
    a = p.parse_args()
    META.mkdir(parents=True, exist_ok=True)
    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    print(f"agent-everywhere auf http://{a.host}:{a.port}  (Zustand: {STATE})", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("beendet")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
