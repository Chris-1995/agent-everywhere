# Agent Everywhere — Brand Book

Agent Everywhere ist ein persönlicher Agent, der auf dem eigenen Server läuft und über viele Geräte erreichbar ist: Handy, Auto, später Desktop. Eine Sitzung ist das Gedächtnis, die Geräte sind austauschbare Ansichten derselben Sitzung. Die Marke zeigt einen kleinen Roboter im Globus: der Agent, der überall funktioniert. Das Design muss auf einem 390-px-Handy, in einer Android-Auto-Liste und später auf dem Desktop funktionieren.

## Stimme

Ruhig, direkt, knapp. Der Agent sagt, was er tut, und fragt nur, wenn eine Entscheidung wirklich offen ist.

- Mit dem Menschen reden, nicht über ihn: „Deine Sitzung läuft weiter.“ statt „Die Sitzung wurde erfolgreich fortgesetzt.“
- Kurze Sätze, Verben vorn: „Neue Sitzung“, „Option wählen“, „Weiter im Chat“.
- Keine Ausrufezeichen, keine Emoji, keine Werbefloskeln, keine Superlative.
- Unsicherheit benennen: „Verbindung zum Server fehlt.“ ist besser als ein ewiges Ladeicon.
- Deutsch als Grundsprache der Oberfläche; Begriffe wie Sitzung, Agent und Kanal bleiben deutsch. Technische Bezeichner aus dem Code (Session-ID, `ses_…`) bleiben unverändert.

## Farben

Semantische Tokens mit hellem und dunklem Theme. Das helle Theme ist das erste und die Rückfallfarbe. Jede Regel unten nennt das Token, das gemeint ist.

- **Flächen.** `surface` ist der App-Hintergrund, `surface-raised` trägt Karten und Listenzeilen, `surface-sunken` liegt unter Eingabefeldern. `line` ist die Haarlinie zwischen Zeilen, `line-strong` ist der Rahmen von Eingabefeldern und Schaltern (mindestens 3:1 auf `surface`).
- **Text.** `ink` für Haupttext, `ink-muted` für Zeitstempel, Rollen und Nebeninfo. Beide sind auf `surface` und `surface-raised` in beiden Themes mindestens 4,5:1.
- **Primary.** Atlantikblau `primary` ist Handlung und Fokus: der eine Hauptknopf pro Bildschirm, die aktive Sitzung, der Fokusrahmen `focus-ring`. Text auf der Füllung ist `on-primary`, nie Weiß per Hand. `primary-soft` tönt die Zeile einer gewählten Sitzung oder den Grund hinter `primary`-Text.
- **Secondary.** Ton `secondary` ist die zweite Stimme: Hinweise, ein selten gesetzter Zweitknopf und die auffällige Bestätigung einer Entscheidungskarte. `secondary-soft` trägt den getönten Grund, `on-secondary` den Text auf der Füllung.
- **Status.** `success` (verbunden, erledigt), `warning` (wartet, Eingabe fehlt), `danger` (Fehler, Löschen), jeweils mit einer `-soft`-Fläche für getönte Zeilen. Farbe allein reicht nie: immer kommt ein Icon oder ein Wort dazu, und die Zustände unterscheiden sich in Helligkeit.
- **Kontrast.** In jedem Theme erreicht Text auf seiner Fläche mindestens 4,5:1; große Schrift ab 24 px und Steuerelemente mindestens 3:1. `line` ist nur dekorativ und nie Rahmen eines bedienbaren Feldes.

## Typografie

Eine Sans-Familie (`Roboto` auf Android, im Web der System-Stapel) in sechs Stufen, dazu eine Mono-Familie für IDs und Pfade.

- `display` 32/38, 600: Begrüßung und Seitentitel. Nur einmal pro Bildschirm.
- `title` 24/30, 600: Dialogtitel.
- `headline` 20/26, 600: Karten- und Abschnittsüberschrift.
- `body` 16/24, 400: Chat, Fließtext, Optionen.
- `label` 14/20, 500: Knöpfe, Zeilen, Feldnamen.
- `caption` 12/16, 500: Zeit, Gerät, Metadaten.
- `mono` 13/20, 400: Sitzungs-IDs und Pfade.

## Abstände und Radien

4-px-Raster: `space-1` 4, `space-2` 8, `space-3` 12, `space-4` 16, `space-6` 24, `space-8` 32, `space-12` 48, `space-16` 64. Bildschirmrand am Handy ist `space-4`, Kartenpolster `space-4`, Abstand zwischen Abschnitten `space-6`.

Radien: `radius-sm` 10 (Chips, Felder, kleine Knöpfe), `radius-md` 16 (Karten, Listenzeilen), `radius-lg` 24 (Bottom-Sheets, große Flächen), `radius-full` für Status-Pills und runde Icon-Knöpfe.

## Logo und App-Icon

- `Logos/ae-mark.svg` — Bildmarke auf 64×64 für hellen Grund: ein blauer Roboter mit Antenne und orangem Antennenpunkt vor einem grauen Globus mit Längen- und Breitengraden. Der Globus steht für „überall“, der Roboter für den Agenten. Ab 24 px.
- `Logos/ae-mark-dark.svg` — dieselbe Marke für dunklen Grund: heller Globus, hellblauer Roboter, oranger Punkt.
- `Logos/ae-wordmark.svg` — Wortmarke „agent everywhere“ in einer Zeile, einfarbig über `currentColor`, für Köpfe und Fußzeilen ab 220 px Breite.
- `Logos/ae-lockup.svg` — Bildmarke links, Wortmarke rechts, für Startbildschirme und Präsentationen auf hellem Grund.
- `App-Icons/app-icon.svg` — fertiges Launcher-Icon 512×512 auf `primary` mit heller Marke.
- `App-Icons/adaptive-foreground.svg`, `adaptive-background.svg`, `adaptive-monochrome.svg` — Android-Adaptive-Icon, 108-dp-Ebenen mit Sicherheitszone; Vordergrund und Monochrom auf 66 dp zentriert, Hintergrund `primary` im hellen Theme.

Die Marke steht nie in einem Satz als Icon, sondern immer als Datei. Sie wird nicht verzerrt, nicht gedreht und nicht in Statusfarben umgefärbt. Auf fremden Fotos liegt sie auf einer ruhigen Fläche, nicht direkt auf unruhigem Bild.

## Session-Icons

Vier 24er-Strichicons für die Sitzungsliste, einfarbig über `currentColor`. Sie sitzen in der Sitzungskarte links vor dem Titel.

- `session-general.svg` — Sprechblase mit drei Punkten: allgemeine Sitzung.
- `session-decision.svg` — Wegweiser mit zwei Richtungen: Sitzung wartet auf eine Entscheidung.
- `session-work.svg` — Aktentasche: Arbeitssitzung.
- `session-factory.svg` — Fabrik mit Antenne und Roboteraugen: Programmier-Factory.

## Illustrationen

- `Illustrations/agent-car.svg` — Roboter mit Antenne im Auto, 120×80, einfarbig. Für leere Zustände und die Head-Unit.

## Bausteine

Dieses System liefert Tokens, Logos, App-Icons, Session-Icons und eine Illustration, noch kein Komponenten-Bundle. Für Oberflächen gilt:

- Genau ein Primary-Knopf pro Bildschirm (`primary`-Füllung, Label in `on-primary`). Alles andere ist leise: `surface-raised` mit `line-strong`-Rahmen und `ink`.
- Karten und Listenzeilen tragen `radius-md` und `surface-raised` auf `surface`. Keine linken Farbbalken, keine Schattenberge; `shadow-card` ist die einzige leise Kante.
- Status erscheint als Pill mit `radius-full`, `-soft`-Fläche und Text in der Statusfarbe, dazu ein Wort. Kein Emoji.
- Jeder Bildschirm hat einen klaren Leer-, Lade- und Fehlerzustand im Text, nicht nur als Spinner.
- Fokus ist sichtbar: 2 px `focus-ring` außen, 2 px Abstand zum Element.

## Consuming this system

`tokens.json` und `tokens.css` sind die Quelle für Farben, Typografie, Abstände und Radien. Werte werden über `var(--<token>)` verwendet, Textstile über die Klassen `display`, `title`, `headline`, `body`, `label`, `caption` und `mono` aus `tokens.css`. Ein Komponenten-Bundle gibt es nicht; `namespace` ist `AgentEverywhere` und bleibt für eine spätere Bundle-Ergänzung reserviert.

Auf einer Design-Canvas die Dateien `tokens.json`, `tokens.css` und `README.md` unter `project/ds/<folder>/` kopieren, `tokens.css` in jedem Artboard nach `support.js` verlinken und einen Eintrag `designSystems` in `project/canvas.json` setzen.

<!-- open-artifacts:usage (generated, do not edit) -->
## Consuming this system (generated — do not edit)

Load the compiled tokens; every token is a CSS custom property and every text style a class:

```html
<link rel="stylesheet" href="tokens.css">
```

Themes: `light`, `dark`. The first applies by default; set `data-theme="<id>"` on any element to switch its subtree.

For example `var(--surface)`, `var(--space-1)`, `var(--radius-sm)`.

Text styles are classes: `<h1 class="display">`.


## Index (generated — do not edit)

- `api/tokens.md` — Tokens
- `api/assets.md` — Assets
- `api/assets/Logos.md` — Logos
- `api/assets/App-Icons.md` — App-Icons
- `api/assets/Session-Icons.md` — Session-Icons
- `api/README.md` — Agent Everywhere Design System — agent reference
<!-- /open-artifacts:usage -->
