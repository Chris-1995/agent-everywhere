# Architektur

## Der Weg eines Satzes

```
Gerät (Handy, Rechner, Auto)
   │  Ton + Kontextkarte
   ▼
Brücke auf dem Pi  ──►  opencode-Dienst (Agent general, Wissensdatenbank)
   │  Antwort satzweise
   ▼
Gerät spricht
```

Kein Hersteller dazwischen, kein Zeitlimit von acht Sekunden, keine Cloud, die den Ton sieht.

## Die drei Kanäle

| Kanal | Eingaben | Ausgaben | Form der Antwort |
|---|---|---|---|
| notebook | Mikrofon, Kamera, Gestik | Ton, Bildschirm | ausführlich, Details auf den Schirm |
| handy | Mikrofon, Kamera wenn gehalten | Ton, kleiner Schirm | kurz, eine Sache nach der anderen |
| auto | Mikrofon über Freisprechen (Schmalband) | nur Ton | höchstens zwei Sätze, keine Listen |

## Kontextkarte

Jeder Satz trägt eine kurze Karte mit, damit der Agent die Form richtig wählt:

```
[Kontextkarte Kanal: auto | Eingaben: mikrofon:schmalband | Ausgaben: lautsprecher |
 Regeln: hoechstens zwei Saetze; keine Listen, keine Tabellen; Rueckfrage nur wenn noetig]
```

Die Karte wird beim Start oder beim Fortsetzen einer Sitzung gewählt, nicht aus Sensoren
geraten. Sie liegt als kleine Datei neben der Sitzung, weil opencode selbst kein Feld dafür
hat. Beim Abschicken stellt die Brücke sie dem Satz voran.

## Wartezeit

Gemessen auf dem Pi: kurze Antwort ohne Werkzeuge 3,3 Sekunden, Antwort mit zwei Blicken in
die Wissensdatenbank rund 30 Sekunden. Deshalb wird nicht geschwiegen, sondern begleitet:

1. Quittung: „Ich schaue nach.“
2. Nach etwa zehn Sekunden ein Zwischenstand.
3. Die Antwort, satzweise gesprochen, während der Rest noch entsteht.

## Sitzungen

Die App ist ein Zugang zu allen Sitzungen, die es auf dem Rechner gibt. Auflisten, anlegen,
fortsetzen, löschen. Im Auto ohne Bildschirm über feste Zurufe („neue Sitzung“, „weiter“,
„die dritte“), die vor dem Agenten abgefangen werden.

## Bausteine

| Baustein | Wo | Sprache |
|---|---|---|
| Brücke | Pi | Python, Standardbibliothek |
| App für Handy und Rechner | Gerät | Kotlin, Compose Multiplatform |
| Auto-Modul | Gerät | Kotlin, Android for Cars App Library |
| Erkennung | Pi | Vosk, deutsches Modell |
| Stimme | Pi | Piper, deutsche Stimme |

Das Auto-Modul ist nicht teilbar: Android Auto erlaubt nur die Template-Oberfläche von Google,
und die gibt es nur für Android. Deshalb ist die geteilte Oberfläche die für Handy und Rechner,
das Auto bekommt eine eigene, kleine Ansicht gegen dieselbe HTTP-Schnittstelle.
