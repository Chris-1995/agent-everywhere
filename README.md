# Agent Everywhere

Mit dem eigenen Agenten sprechen, egal wo man gerade ist: am Schreibtisch, am Laufband,
unterwegs am Handy, im Auto über die Freisprechanlage. Der Agent bleibt derselbe, nur der
Kanal wechselt.

Das Gehirn ist der laufende opencode-Dienst auf dem Raspberry Pi samt Agent `general` und
Wissensdatenbank. Dieses Repository enthält die Vermittlungsschicht dazwischen: einen kleinen
Dienst auf dem Pi, die App, und das projektbezogene Wissen.

## Stand

| Teil | Zustand |
|---|---|
| Brücke auf dem Pi (`pi/bridge.py`) | läuft: Sitzungen auflisten, anlegen, löschen, Kanal setzen, Satz abschicken |
| Antwort auslesen | offen, siehe `wissen/opencode-api.md` |
| Spracherkennung und Stimme auf dem Pi | geplant, Vosk und Piper |
| App (Kotlin, Compose Multiplatform) | geplant |
| Auto-Modul (Android Auto, Templates) | geplant |
| Wissensdatenbank mit MCP-Server | vorhanden, `wissen/` |

## Aufbau

```
agent-everywhere/
  pi/        Brücke zwischen App und opencode-Dienst
  app/       App für Handy, Rechner und Auto
  docs/      Architektur, Entscheidungen, Betrieb
  wissen/    Projektwissen für Agenten, mit eigenem MCP-Server
```

## Brücke starten

```bash
python3 pi/bridge.py --port 8787
curl localhost:8787/health
curl "localhost:8787/sessions?limit=5"
```

Die Brücke spricht den Dienst über `opencode api` an. Das bringt die Anmeldung mit und kostet
rund eine halbe Sekunde je Aufruf. Ein eigener Agentenprozess (`opencode run`) braucht dagegen
rund vierzig Sekunden nur zum Starten und ist für ein Gespräch unbrauchbar.

## Warum kein Alexa-Skill

Ein eigener Alexa-Skill wäre der offizielle Weg, hat aber drei harte Nachteile: acht Sekunden
Zeit für die Antwort, keine freie Formulierung ohne gepflegtes Sprachmodell, und ein
Entwicklerkonto bei Amazon plus einen von außen erreichbaren Endpunkt. Für ein Gespräch mit
einem Agenten, der in die Wissensdatenbank schaut, ist das der falsche Rahmen.

## Lizenz

Noch nicht festgelegt.
