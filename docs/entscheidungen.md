# Entscheidungen

Festgehalten, damit sie nicht in jeder Sitzung neu verhandelt werden. Datum jeweils der Tag der
Entscheidung.

## E1 · Kein Alexa-Skill (28.11.2026)

Ein eigener Skill hätte acht Sekunden Zeit für die Antwort, verlangt ein gepflegtes Sprachmodell
für freie Sätze und einen Endpunkt, den Amazon aus dem Internet erreicht.

Verworfen. Der Echo bleibt höchstens Lautsprecher für Ansagen.

## E2 · Der Agent bleibt das Gehirn (29.11.2026)

Kein Realtime-Sprachmodell führt das Gespräch. Sonst wäre der eigene Agent samt Wissensdatenbank
nur noch ein Werkzeug, das gelegentlich aufgerufen wird.

Folge: keine Unterbrechungen mitten im Satz, dafür arbeitet der Agent mit vollem Wissen.

## E3 · Sitzungen statt eines festen Gesprächs (29.11.2026)

Die App listet die vorhandenen opencode-Sitzungen, legt neue an und arbeitet an bestehenden
weiter. Auch per Zuruf im Auto.

## E4 · Eingänge gehören zur Sitzung (29.11.2026)

Beim Start oder Fortsetzen wird gewählt, was mitgeht: Mikrofon, Kamera, beides, nichts. Keine
automatische Ortserkennung, weil falsch geraten schlimmer ist als gefragt.

## E5 · Wartezeit begleiten (29.11.2026)

Quittung, Zwischenstand, dann die Antwort satzweise. Bei dreißig Sekunden Wissenssuche ist
Schweigen unangenehm, und ein Realtime-Modell gibt es nicht (siehe E2).

## E6 · Sprache lokal auf dem Pi (29.11.2026)

Vosk für die Erkennung, Piper für die Ausgabe. Kostenlos, kein Ton nach draußen, gleich klingend
auf jedem Kanal. Wenn die Erkennungsquote nicht reicht, wird nur dieser eine Teil getauscht.

## E7 · Android zuerst (29.11.2026)

Reihenfolge: Handy und Auto, dann Rechner. Das Auto hat die härtesten Vorgaben; wenn es dort
läuft, ist der Rest Oberfläche über derselben Schnittstelle.

## E8 · Kotlin mit Compose Multiplatform (29.11.2026)

Eine Sprache für Android, Rechner und später iPhone. Das Auto-Modul ist ohnehin Android, damit
liegt alles in einem Projekt.

TypeScript wäre für Handy und Rechner möglich gewesen, aber nicht für den Autobildschirm.

## E9 · Bauen bei GitHub Actions (29.11.2026)

Zwei­tausend Minuten im Monat bei privaten Depots, unbegrenzt bei öffentlichen. Der Pi kann keinen
Android-Build stemmen. Öffentlich stellen bleibt eine Option, wenn die Minuten nicht reichen.

## E10 · Paket direkt installieren (29.11.2026)

Kein Store, keine Freigabe. Für Android Auto muss einmal der Entwicklermodus samt unbekannter
Quellen an sein. Play Store später, wenn andere die App nutzen sollen.

## E11 · Gestik später (29.11.2026)

Die Kontextkarte hat ein Feld für Merkmale, es bleibt erst mal leer.

## E12 · Eigenes Projektwissen im Repository (29.11.2026)

Das Wissen zu diesem Projekt liegt als Markdown unter `wissen/`, mit einem kleinen MCP-Server
davor. Nicht in der allgemeinen Wissensdatenbank des Rechners, weil es mit dem Code wandern soll.
