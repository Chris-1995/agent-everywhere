# Research: rendering a Lavish HTML page as Android Auto templates on the fly

Ticket: #123. Branch: `research-android-auto-lavish`. Checked on 2026-12-21 against the
Android for Cars App Library docs and the owner's answers from Lavish round 5.

## Owner decisions (round 5)

- Q1 A: inputs from the car go back through the bridge to the Lavish page and the agent.
- Q2 A: supported elements are rendered; the rest is summarized as text with a hint that
  the full page is on the phone.
- Q3 A + note: text boxes use speech-to-text; when the pop-up opens, the microphone icon
  sits at the bottom, the user taps the box, taps the mic and speaks into it. The
  keyboard is possible but not good for long text.

## What Car App Library templates can do

Sources: Android for Cars App Library template docs, templated app requirements, and the
`androidx.car.app.model` reference (checked 2026-12-21).

| Template | What it offers | Limits |
|---|---|---|
| `ListTemplate` / `SectionedItemTemplate` | Rows with title, secondary text, icon/image, tap action, toggle or radio button; sections with headers | About 2 lines of secondary text while driving (more when parked); do not mix radio rows with other rows; row limit from `ConstraintManager` |
| `PaneTemplate` | 1 to 4 non-tappable rows, up to 2 buttons, optional large image | Rows cannot be tapped; good for detail + actions |
| `MessageTemplate` | Short message, optional icon/image/loading spinner, up to 2 buttons | At most 2 lines of text |
| `LongMessageTemplate` | Several paragraphs | Parked only |
| `SearchTemplate` | Search bar + result list | Keyboard only when parked; while driving the driver uses speech-to-text |
| `GridTemplate` | Grid of items with icon/image, title, secondary text, badge | At least 6 items |
| `TabTemplate` | 2 to 4 tabs holding list/grid/search/pane/message templates | Tabs need icon and title |

Other rules that matter:

- Task flow at most 5 templates; the 5th must be Navigation, Message, Pane, Media
  playback, Sign-in or Long message. Keep flows to 2–3 steps.
- No free HTML/WebView layout, no custom JS, no arbitrary SVG rendering. Images and icons
  are supported where the template allows them.
- Toggles live only in list rows; no animated content while driving; refresh rules apply.
- Voice input: `CarAudioRecord` records from the car microphone after permission and audio
  focus; the app provides a microphone entry point. The library shows a recording
  indicator and sends the recording to the app; recognition is the app's job.
- Keyboard is often unavailable while driving (`limitedUserInterfaces`); text input is
  never the main path.

## Mapping proposal

The bridge converts the Lavish HTML into a small structured page model, then the car
module renders it with a handful of templates. Suggested model:

```json
{
  "title": "Page title",
  "blocks": [
    {"type": "text", "text": "..."},
    {"type": "rows", "items": [{"id": "a", "title": "...", "text": "...", "selected": false}]},
    {"type": "buttons", "items": [{"id": "ok", "label": "..."}]},
    {"type": "input", "id": "note", "label": "...", "value": "..."}
  ]
}
```

- Headings/paragraphs/lists -> `PaneTemplate` rows (up to 4) or a `ListTemplate` of rows;
  long text falls back to `LongMessageTemplate` when parked or a text summary while
  driving.
- Radio groups -> `ListTemplate` rows with radio buttons.
- Buttons -> row tap actions, `Pane` actions or action strip (at most 2 actions).
- Text boxes -> `SearchTemplate` (parked keyboard) or the microphone entry point with
  speech-to-text; the transcribed text fills the input.
- Images/icons -> `Row` image or `Pane` large image where the template allows; arbitrary
  SVG/graphics cannot be rendered and fall into the text summary fallback.
- Interactions: the car sends `{pageId, elementId, value}` to the bridge; the bridge
  writes the input into the Lavish session / agent prompt and returns the updated page
  model, so the car refreshes.
- Fallback: render every supported block; append a short text summary of unsupported
  blocks and a hint that the full page is on the phone.

## Risks

- HTML -> structured model conversion must be conservative; free-form layouts, custom JS
  and SVG will not survive. A declared Lavish data block or a small parser for common
  tags/controls is safer than trying to interpret arbitrary CSS.
- Driving restrictions make long forms impractical; keep car pages to short tasks.
- The 5-step task limit constrains multi-step pages.
- `CarAudioRecord` needs microphone permission and audio focus; recognition happens
  outside the library.

## Recommendation

Build a bridge-side HTML -> `CarPage` converter for a conservative subset (headings,
text, rows, radio groups, buttons, inputs, simple images), render it with
`ListTemplate`/`PaneTemplate`/`MessageTemplate`/`SearchTemplate`, use speech-to-text for
inputs, send answers back through the bridge, and show the text fallback with a
phone-page hint. This matches the owner's round 5 answers and is feasible with the
current messaging car app category.
