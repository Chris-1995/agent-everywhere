#!/usr/bin/env python3
"""MCP-Server für das Projektwissen unter wissen/*.md.

Kein Index, keine Einbettung: die Dateien sind klein, gesucht wird über Zeilen.
Protokoll: JSON-RPC 2.0 über die Standardleitung, eine Nachricht je Zeile.

Nutzung als Server (so ruft opencode ihn auf):
    python3 wissen/mcp/server.py

Nutzung von Hand:
    python3 wissen/mcp/server.py --suchen "Kontextkarte"
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

WURZEL = Path(__file__).resolve().parents[1]
PROTOKOLL = "2025-06-18"
NAME = "agent-everywhere-wissen"
VERSION = "0.1.0"

WERKZEUGE = [
    {
        "name": "wissen_suchen",
        "description": "Sucht im Projektwissen (wissen/*.md) und gibt Fundstellen mit Pfad und Zeile zurück.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string", "description": "Suchbegriffe, natürliche Sprache genügt"},
                "limit": {"type": "integer", "description": "höchstens so viele Treffer", "default": 5},
            },
            "required": ["query"],
        },
    },
    {
        "name": "wissen_lesen",
        "description": "Gibt eine Wissensdatei vollständig zurück, zum Beispiel wissen/opencode-api.md.",
        "inputSchema": {
            "type": "object",
            "properties": {"pfad": {"type": "string", "description": "Pfad relativ zum Repository"}},
            "required": ["pfad"],
        },
    },
]


def _dateien() -> list[Path]:
    return sorted(p for p in WURZEL.rglob("*.md") if "mcp" not in p.parts)


def _absaetze(pfad: Path) -> list[tuple[int, str]]:
    """Absätze mit Startzeile. Überschriften bleiben für sich."""
    text = pfad.read_text(encoding="utf-8", errors="replace")
    bloecke, puffer, start = [], [], 0
    for nummer, zeile in enumerate(text.splitlines(), start=1):
        if not zeile.strip():
            if puffer:
                bloecke.append((start, "\n".join(puffer)))
                puffer = []
            continue
        if not puffer:
            start = nummer
        puffer.append(zeile)
    if puffer:
        bloecke.append((start, "\n".join(puffer)))
    return bloecke


def suchen(query: str, limit: int = 5) -> list[dict]:
    begriffe = [w for w in re.split(r"\W+", query.lower()) if len(w) > 2]
    if not begriffe:
        return []
    treffer = []
    for pfad in _dateien():
        for zeile, block in _absaetze(pfad):
            heu = block.lower()
            punkte = sum(heu.count(b) for b in begriffe)
            if punkte:
                treffer.append({
                    "pfad": str(pfad.relative_to(WURZEL.parent)),
                    "zeile": zeile,
                    "punkte": punkte,
                    "text": block[:1200],
                })
    treffer.sort(key=lambda t: (-t["punkte"], t["pfad"], t["zeile"]))
    return treffer[:limit]


def _als_text(treffer: list[dict]) -> str:
    if not treffer:
        return "Keine Treffer im Projektwissen."
    teile = []
    for t in treffer:
        kopf = f"{t['pfad']}:{t['zeile']}"
        teile.append(f"### {kopf}\n{t['text']}")
    return "\n\n".join(teile)


def _antwort(kennung, ergebnis=None, fehler=None) -> dict:
    nachricht = {"jsonrpc": "2.0", "id": kennung}
    if fehler is not None:
        nachricht["error"] = fehler
    else:
        nachricht["result"] = ergebnis
    return nachricht


def _werkzeug_aufruf(name: str, args: dict) -> dict:
    if name == "wissen_suchen":
        query = (args.get("query") or "").strip()
        if not query:
            return {"content": [{"type": "text", "text": "query fehlt"}], "isError": True}
        grenze = int(args.get("limit") or 5)
        return {"content": [{"type": "text", "text": _als_text(suchen(query, grenze))}], "isError": False}
    if name == "wissen_lesen":
        pfad = (args.get("pfad") or "").strip().lstrip("/")
        ziel = (WURZEL.parent / pfad).resolve()
        if WURZEL.parent not in ziel.parents and ziel != WURZEL.parent:
            return {"content": [{"type": "text", "text": "Pfad außerhalb des Repositories"}], "isError": True}
        if not ziel.exists():
            return {"content": [{"type": "text", "text": f"{pfad} gibt es nicht"}], "isError": True}
        return {"content": [{"type": "text", "text": ziel.read_text(encoding="utf-8", errors="replace")}],
                "isError": False}
    return {"content": [{"type": "text", "text": f"unbekanntes Werkzeug: {name}"}], "isError": True}


def beantworten(nachricht: dict) -> dict | None:
    methode = nachricht.get("method")
    kennung = nachricht.get("id")
    params = nachricht.get("params") or {}

    if methode == "initialize":
        version = params.get("protocolVersion") or PROTOKOLL
        return _antwort(kennung, {
            "protocolVersion": version,
            "capabilities": {"tools": {}},
            "serverInfo": {"name": NAME, "version": VERSION},
        })
    if methode in ("notifications/initialized", "initialized"):
        return None
    if methode == "ping":
        return _antwort(kennung, {})
    if methode == "tools/list":
        return _antwort(kennung, {"tools": WERKZEUGE})
    if methode == "tools/call":
        return _antwort(kennung, _werkzeug_aufruf(params.get("name", ""), params.get("arguments") or {}))
    if methode in ("shutdown", "exit"):
        return _antwort(kennung, {})
    if methode is None:
        return None
    return _antwort(kennung, fehler={"code": -32601, "message": f"unbekannte Methode: {methode}"})


def main() -> int:
    if "--suchen" in sys.argv:
        try:
            query = sys.argv[sys.argv.index("--suchen") + 1]
        except IndexError:
            print("Aufruf: server.py --suchen \"begriff\"", file=sys.stderr)
            return 2
        print(_als_text(suchen(query)))
        return 0

    for zeile in sys.stdin:
        zeile = zeile.strip()
        if not zeile:
            continue
        try:
            nachricht = json.loads(zeile)
        except json.JSONDecodeError:
            continue
        antwort = beantworten(nachricht)
        if antwort is not None:
            sys.stdout.write(json.dumps(antwort, ensure_ascii=False) + "\n")
            sys.stdout.flush()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
