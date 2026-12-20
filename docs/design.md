# Design system

`design/agent-everywhere/` is the source of the Agent Everywhere design system,
imported from Open Artifacts (see `ORIGIN.md`). `tokens.json` is the truth for all
values; `tokens.css`, `README.md` and `api/` are the web and reference views.
The assets are SVG originals.

## Tokens and themes

- `shared/src/commonMain/.../DesignTokens.kt` mirrors every colour (light and dark),
  type style, spacing, radius and shadow from `tokens.json`.
  `tests/test_project.py` parses both files and fails when a value drifts.
- `app`: `AgentEverywhereTheme` builds the Material3 light and dark schemes,
  typography and shapes from those definitions and exposes the full token set as
  `AeTheme.colors` and `AeTheme.type`. Screens use those values and `DesignTokens`
  spacing/radii instead of local colour or size values.
- `car`: `CarTheme` turns token colours into day/night `CarColor` pairs and tints
  icons with them. Android Auto templates only accept colour on icons and actions;
  the rest stays with the host.
- The status tokens `success`, `warning` and `danger` map to status tones shared by car
  and phone (`statusTone` in `ConnectionStatus.kt`). The bridge, shield, slashed offline
  and static checking (bridge with broken deck) vectors live in
  `shared/src/androidMain/res/drawable/` (`ic_status_*`); `StatusIcons.kt` maps each state
  to its drawable. The checking glyph is static because car template hosts render header
  action icons without starting animated drawables; the phone pulses the same glyph.
- The phone shows both status icons permanently in the top-right corner of the session
  list, chat and decision screens (#74). Connected uses the success tone without a label,
  checking adds the amber `Bridge checking` label and offline adds the danger-coloured
  `Bridge offline` / `VPN offline` labels. Labels sit to the left of the fixed icon
  pills, so the icons keep their positions when the state changes.

## Assets and icons

- The adaptive launcher icon in `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`
  uses the converted `adaptive-foreground`, `adaptive-background` and
  `adaptive-monochrome` SVGs; the app manifest points at it.
- The four logos are vector drawables under `app/src/main/res/drawable/`. The
  wordmark and lockup text is converted to outlines because Android
  `VectorDrawable` has no text element; the SVG remains the original in `design/`.
- The four session icons are vector drawables under
  `shared/src/androidMain/res/drawable/` and inherit the current colour, so the
  surface chooses the tint.

## Session kinds

Every session has one kind: `general`, `decision`, `work` or `factory`.

The bridge sets `kind` in `GET /sessions`:

1. an open decision card makes the session `decision`;
2. a session whose `location.directory` is inside the software-factory workspace
   (`/mnt/oc-storage/factory`, override `SOFTWARE_FACTORY_WORKSPACES`) is `factory`;
   software-factory runs use `opencode run` without a session agent;
3. otherwise the opencode session's `agent` name is used when it is one of the four
   kinds;
4. unknown or missing values fall back to `general` (the chat icon).

The Kotlin client maps wire values through `SessionKind.fromWire` and falls back to
`GENERAL` for unknown or missing values. The kind-to-icon mapping lives in one place,
`SessionIcons.kt` (`SessionKind.iconRes()`); adding a kind means adding the enum
entry and its vector drawable there, not editing the list screens. The car session
list (and chat header) show the icon; the phone session list shows the same icon and
the phone chat header shows it next to the title. Chat history carries the assistant
message `agent` field when opencode provides it; assistant turns are labelled with
`messageSenderLabel`, which uses the session kind (a factory runner shows `Factory`)
before falling back to the agent name or `Agent`.
