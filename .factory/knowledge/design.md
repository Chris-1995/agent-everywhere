# Design

The complete design sources live in this repository.

- `design/agent-everywhere/` is the design system. `tokens.json` is the source of
  truth for colours, typography, spacing, radii and shadows; `tokens.css`, the
  `api/` reference files and `README.md` are generated or explanatory views. Brand
  files and icons are SVG originals under `assets/`.
- `design/app-design/` is the app design canvas. `canvas.json` lists the pages:
  overview (`Main`, `Palette`), phone (`Sessions`, `Chat`, `Decision`,
  `Session-New`, `Dark`) and car (`Head-Unit`). The boards are `*.dc.html`.
- `docs/design.md` maps tokens and assets into the Kotlin theme, icon resources and
  session-kind mapping. `docs/screenshots/` holds captures of the mockups.

## Brand state

The brand book is `design/agent-everywhere/README.md`. Current feedback: the mark
has a globe with latitude and longitude lines and no arcs; the illustration
`agent-car.svg` was removed; the four session icons stay. The explicit token
values are in `tokens.json`; code and docs refer to the tokens rather than repeating
hex values.

## Implementation contract

`shared/src/commonMain/.../DesignTokens.kt` mirrors `tokens.json`; the Python tests
fail on drift. The adaptive launcher icon and logo vector drawables live in `app`,
the session icons and status vectors in `shared`. `SessionKind` is `general`,
`decision`, `work` or `factory`; an open decision card wins, otherwise the opencode
agent name is used when it is one of those values, else `general`.

## Provenance

Both Open Artifacts sources were imported into this repository on 2026-12-18 and
2026-12-19. The Open Artifacts artifact IDs are `art_0mxt4yvrue0bbe86def9a768f`
(design system) and `art_0mxt52ld70e64cf0f177bae97` (app design canvas). The files
in `design/` are now the source of truth; see the `ORIGIN.md` files there.
