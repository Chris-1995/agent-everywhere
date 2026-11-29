# Schnittstelle des opencode-Dienstes

Der Dienst läuft auf `127.0.0.1:49374`. Er verlangt eine Anmeldung: ein `curl` auf `/api/...`
bekommt 401. Das Kommando `opencode api` bringt die Anmeldung mit und ist der Weg, den die
Brücke benutzt.

## Aufrufe, die tragen

| Aufruf | Wirkung | Gemessen |
|---|---|---|
| `GET /api/session` | alle Sitzungen mit Titel, Agent, Zeit | 0,47 s |
| `POST /api/session` | Sitzung anlegen, `{"title","agent"}` | 0,5 s |
| `GET /api/session/<id>` | eine Sitzung samt Zustand (`time.busy`) | 0,4 s |
| `GET /api/session/<id>/message` | Verlauf der Sitzung | 0,4 s |
| `POST /api/session/<id>/prompt` | Satz in die Sitzung legen, `{"text"}` | 0,45 s |
| `POST /api/session/<id>/generate` | Antwort erzeugen, `{"prompt"}`, blockiert | 71 s (!) |
| `POST /api/session/<id>/interrupt` | laufende Antwort abbrechen | nicht geprüft |
| `DELETE /api/session/<id>` | Sitzung löschen | unter 1 s |
| `GET /openapi.json` | die eigene Schnittstellenbeschreibung | 152 Pfade |

Die vollständige Beschreibung ist jederzeit abrufbar mit
`opencode api GET /openapi.json` und ist die Wahrheit, nicht diese Datei.

## Fallstricke

**`prompt` allein erzeugt keine Antwort.** Der Aufruf legt den Satz als Nachricht ab
(`"delivery": "steer"`) und antwortet sofort. Die Antwort entsteht erst durch `generate` oder
durch einen laufenden Agenten. Wer nur `prompt` schickt, wartet ewig auf Text.

**`generate` blockiert.** Ein Aufruf mit einer Rückfrage an die Wissensdatenbank lief 71 Sekunden
und lieferte `data.text` als leeren String, obwohl `tokens.output` gefüllt war. Der Antworttext
scheint bei Assistant-Nachrichten im Feld `content` zu liegen, nicht in `text`. Das ist offen und
muss geklärt werden, bevor die App den Verlauf anzeigen kann.

**Assistant-Nachrichten haben ein anderes Schema als User-Nachrichten.** User: `id, text, time,
type`. Assistant: `id, agent, content, cost, finish, model, rawFinish, time, tokens, type`.

**Nachrichten hängen nicht an `time.updated` der Sitzung.** Eine Sitzung kann `time.busy` gesetzt
haben und trotzdem keine Antwort liefern, wenn der Lauf nicht angestoßen wurde.

**`opencode run` ist kein Weg für Sprache.** Gemessen: 43,7 Sekunden gesamt bei 3,3 Sekunden
Modellzeit. Der Rest ist Prozessstart, Plugins, MCP-Server, Sitzungsverwaltung.

## Ein Aufruf aus Python

```python
subprocess.run(["opencode", "api", "GET", "/api/session"], capture_output=True, text=True)
```

Bei Fehlern steht in der ersten Zeile der Ausgabe `HTTP 404 Not Found`, danach der Rumpf.
