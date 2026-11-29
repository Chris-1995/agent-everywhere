# Das Projekt

**Agent Everywhere** bringt den eigenen Agenten an jeden Ort, an dem man gerade ist.

## Was es ist

Eine App auf Handy, Rechner und im Auto, die mit dem opencode-Dienst auf dem Raspberry Pi
spricht. Der Agent ist `general`, also der Agent dieses Rechners mit Wissensdatenbank, Werkzeugen
und Gedächtnis. Die App ist nur Kanal und Anzeige.

## Was es nicht ist

- Kein Alexa-Skill und keine Anbindung an Amazon. Der Echo kann höchstens Ansagen vorlesen.
- Kein Realtime-Sprachmodell, das das Gespräch führt. Sonst wäre der eigene Agent nur noch ein
  Werkzeug.
- Keine Cloud-Spracherkennung als Vorgabe. Erkennung und Ausgabe laufen auf dem Pi.
- Kein Assistent für andere Leute. Ein Nutzer, ein Konto, ein Rechner.

## Die vier Teile

| Teil | Ort | Aufgabe |
|---|---|---|
| Brücke | Pi, `pi/bridge.py` | Sitzungen verwalten, Kontextkarte, Sätze weiterreichen |
| Erkennung und Stimme | Pi | Ton zu Text, Text zu Ton |
| App | Handy und Rechner | Sitzungsliste, Sprechknopf, Verlauf |
| Auto-Modul | Android | dieselbe Liste als Template im Auto |

## Zahlen, die das Design bestimmen

Gemessen am 29.11.2026 auf dem Pi:

| Vorgang | Dauer |
|---|---|
| Auftrag über die Dienstschnittstelle angenommen | 0,45 bis 0,5 s |
| Antwort ohne Werkzeuge | 3,3 s |
| Antwort mit zwei Blicken in die Wissensdatenbank | rund 30 s |
| Start eines eigenen Agentenprozesses (`opencode run`) | rund 40 s |

Die letzte Zeile ist der Grund, warum die Brücke mit dem laufenden Dienst redet statt mit
`opencode run` zu arbeiten.
