# Die App

Status: geplant. Hier entsteht der Kotlin-Teil mit Compose Multiplatform.

## Was hineinkommt

**Gemeinsam (Android und Rechner)**

- Sitzungsliste mit Titel, Zeit, Kanal
- Chat-Ansicht der gewählten Sitzung
- Sprechknopf: halten, sprechen, loslassen
- Kanalwahl: Mikrofon, Kamera, Ausgabe
- Anbindung an die Brücke auf dem Pi über HTTP

**Nur Android**

- Auto-Modul mit der Android for Cars App Library
- Kategorie `androidx.car.app.category.MESSAGING`
- `ConversationItem` je Sitzung in einer `ListTemplate`
- Antworten per Zuruf über `RemoteInput`
- Benachrichtigungen im `MessagingStyle`, damit Android Auto sie annimmt

## Warum das Auto-Modul nicht teilbar ist

Android Auto erlaubt nur die Templates von Google. Sie sind Android und Kotlin, es gibt keine
Umsetzung für andere Oberflächen-Werkzeuge. Die Auto-Ansicht ist deshalb eine eigene, kleine
Schnittstelle gegen dieselbe HTTP-Anbindung.

## Vorgaben, die aus den Entscheidungen folgen

- Android zuerst, Rechner danach (`docs/entscheidungen.md`, E7)
- Kotlin mit Compose Multiplatform (E8)
- Paket direkt installieren, kein Store (E10)
- Bau bei GitHub Actions (E9)

## Was die App von der Brücke braucht

| Aufruf | Zweck |
|---|---|
| `GET /sessions` | Liste |
| `POST /sessions` | neue Sitzung, Titel aus dem ersten Satz |
| `POST /sessions/<id>/say` | Satz abschicken |
| `GET /sessions/<id>/kanal` | Kanal lesen |
| `POST /sessions/<id>/kanal` | Kanal setzen |
| `DELETE /sessions/<id>` | Sitzung löschen |

Der Verlauf einer Sitzung fehlt noch. Sobald geklärt ist, wo der Antworttext liegt
(`wissen/opencode-api.md`), kommt `GET /sessions/<id>/verlauf` dazu.
