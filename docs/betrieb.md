# Betrieb

## Brücke

```bash
python3 pi/bridge.py --port 8787
```

Zustand liegt unter `~/.local/share/agent-everywhere/`, überschreibbar mit
`AGENT_EVERYWHERE_STATE`. Dort liegt je Sitzung eine JSON-Datei mit der Kontextkarte.

Aufrufe:

```bash
curl localhost:8787/health
curl "localhost:8787/sessions?limit=10"
curl -X POST localhost:8787/sessions -d '{"titel":"Frage am Laufband","kanal":"notebook"}'
curl -X POST localhost:8787/sessions/<id>/say -d '{"text":"Was stand gestern im Nachtlauf?"}'
curl localhost:8787/sessions/<id>/kanal
curl -X POST localhost:8787/sessions/<id>/kanal -d '{"kanal":"auto"}'
curl -X DELETE localhost:8787/sessions/<id>
```

## Zugang von außen

Die Brücke lauscht nur auf `127.0.0.1`. Für das Handy kommt sie über Tailscale an den Rand:

```bash
tailscale serve --bg --https 8443 http://127.0.0.1:8787
```

Damit ist sie im Tailnet unter `https://opencode-server.tail310833.ts.net:8443` erreichbar und
nicht im offenen Internet. Funnel bleibt aus.

## Dienste auf dem Rechner

| Dienst | Port | Zweck |
|---|---|---|
| opencode | 49374 | Agent, Sitzungen, Werkzeuge |
| lavish | 4387 | Review-Oberflächen |
| Brücke | 8787 | dieses Projekt |

## Prüfen

```bash
python3 -m py_compile pi/bridge.py
python3 -m pytest -q          # sobald Tests da sind
```
