# Projektwissen

Hier steht, was ein Agent über dieses Projekt wissen muss, in kurzen Markdown-Dateien. Kein
Vektorindex, keine Einbettung, keine Nachführung: die Dateien sind klein genug, um sie zu suchen.

## Was hier hineingehört

Fakten über das Projekt: wie die Teile heißen, wie sie zusammenspielen, welche Zahlen gemessen
wurden, wo es klemmt. Entscheidungen und ihre Begründung stehen in `../docs/entscheidungen.md`,
Verhaltensregeln für Agenten gehören nicht hierher, sondern in die Agenten-Definition.

## Suchen

```bash
python3 mcp/server.py --suchen "Kontextkarte"
```

Oder als MCP-Server im Agenten. Eintrag in `opencode.json`:

```jsonc
{
  "mcp": {
    "servers": {
      "agent-everywhere": {
        "type": "local",
        "command": ["python3", "/home/pi/code/agent-everywhere/wissen/mcp/server.py"],
        "cwd": "/home/pi/code/agent-everywhere"
      }
    }
  }
}
```

Werkzeuge des Servers: `wissen_suchen` und `wissen_lesen`.

## Dateien

| Datei | Inhalt |
|---|---|
| `projekt.md` | Was das Projekt ist und was es nicht ist |
| `opencode-api.md` | Schnittstelle des Dienstes, gemessene Zeiten, Fallstricke |
| `kanaele.md` | Die drei Kanäle und ihre Regeln |
