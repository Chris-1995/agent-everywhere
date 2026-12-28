# Architecture

## The path of a sentence

```
device (phone, desktop, car)
   │  audio + context card
   ▼
bridge on the Pi  ──►  opencode service (agent general, knowledge base)
   │  answer, sentence by sentence
   ▼
device speaks
```

For a typed sentence: no vendor in between, no eight-second limit, no cloud that sees the
audio. A voice message is the one exception - the bridge sends the recording to OpenCode Go
for transcription (see [operations.md](operations.md#voice-messages-audio)), because the Pi
does not run a speech recognizer.

## The three channels

| Channel | Inputs | Outputs | Form of the answer |
|---|---|---|---|
| notebook | microphone, camera, gestures | audio, screen | detailed, details on the screen |
| phone | microphone, camera when held | audio, small screen | short, one thing at a time |
| car | microphone via speakerphone (narrowband) | audio only | at most two sentences, no lists |

## Context card

Every sentence carries a short card so the agent picks the right form:

```
[context card channel: car | inputs: microphone:narrowband | outputs: speaker |
 rules: at most two sentences; no lists, no tables; ask only when needed]
```

The card is chosen when a session starts or resumes, not guessed from sensors. It lives as
a small file next to the session, because opencode has no field of its own for it. When a
sentence is sent, the bridge puts the card in front of it.

## Decision card

For a decision the agent posts a card as JSON to `POST /sessions/<id>/card`. The bridge
stores it per session under the state directory and serves it at
`GET /sessions/<id>/card`, gzip-encoded when the request carries
`Accept-Encoding: gzip`. The card has `title`, `subtitle` and `questions[]`, each with
`id`, `label`, `options[]` (`id`, `label`, optional `hint`) and optional `recommended`.
A missing card returns 404; a body that is not a JSON object with a `questions` list
returns 400. Phone and head unit show the same card.

Answers arrive at `POST /sessions/<id>/decision` as `{"question", "option", "end"}`.
Unknown questions and options return 400, a missing or closed card returns 404. The first
answer per question wins and is stored under `answers` in the card file. A new answer posts
a prompt to opencode: the channel's context card, then `Decision: <question label>:
<option label>`. The same answer again returns 200 without a prompt, a conflicting answer
returns 409. `end: true` closes the card after the answer, so `GET /sessions/<id>/card` and
further decisions return 404.

## Lavish pages

Lavish review pages are attached to sessions and chat messages. A Lavish review URL is an
`http(s)` URL on port `4387` with a path `/session/<key>`, where `<key>` is letters,
digits and hyphens; backticks, asterisks, underscores, quotes and trailing punctuation
around a URL in Markdown text are not part of it. The bridge extracts such URLs from
message text (the primary path) and also accepts them directly at
`POST /sessions/<id>/page` with `{"url", "title"}`; anything else returns 400. Stored pages
live in `STATE/pages/<sid>.json` as a list of `url`, `title`, `updated` entries, where
`updated` is epoch milliseconds like opencode message times. Posting or seeing an existing
URL moves its entry to the end with the newer timestamp and keeps a stored title.

Extraction scans every message returned by a history fetch, not only the visible preview
window. That covers the plain `/history` route, `/history/hash`, `/history?after=<hash>`
(tail and reset windows alike) and older pages via `/history?before=<cursor>`, so a client
that refreshes through its chat cache or scrolls back still stores the Lavish URLs it
sees. A `GET /sessions` load without `history` scans the latest
window of each session once (cached by the session's `updated` timestamp), so a cold list
still reports Lavish URLs from the latest messages; the bound is the fetched window (at
least the latest 20 raw messages). The preview cache keeps the whole visible window of the
fetch, so the phone's two-step list (`GET /sessions` followed by
`GET /sessions?limit=10&history=5`) reuses that fetch instead of calling opencode per
session a second time.

`GET /sessions` returns `page` (the latest URL or `null`) and `pages` (all stored and
extracted entries, newest last) per session. Chat messages carry the opencode message
`id` when present; those whose text contains a Lavish URL also carry an extra `page`
field next to `role`, `text` and `time`. Messages without a URL keep the other fields
only. Turn responses carry `page` on the answer when it contains a URL and on the
`user` object when the prompt does. Deleting a session removes its page file along with
its channel, card and turn files; a finishing turn monitor records the answer's pages
only while its turn file still exists, so it cannot recreate the page file after the
session is deleted. Deleting a session bumps a per-session page generation, and every
path that remembers pages — a history fetch, a `say` prompt and its turn monitor —
passes the generation it captured and drops its remembered pages when the generation
no longer matches, so none of them can recreate the page file after a delete.

## Car Lavish pages

Android Auto cannot render arbitrary HTML, so the bridge converts a session's Lavish
page into a conservative `CarPage` model on demand (`GET /sessions/<id>/car-page`):
headings/text, rows, radio groups, buttons, text inputs and simple images. The car
module renders that model with `ListTemplate` (`SectionedItemTemplate` on newer hosts),
`PaneTemplate` for short read-only pages, `MessageTemplate` for loading/errors/fallback
and `SearchTemplate` for text input. Unsupported blocks are skipped and summarized with
a hint that the full page is on the phone; the bridge delivers final rows already within
the host's list and text limits. The bottom `Speak answer` microphone row opens the
speech-first `SearchTemplate` (keyboard off by default), and each interaction is posted
back via `POST /sessions/<id>/page/interaction`, which validates the element, queues a
Lavish prompt for the agent and returns the updated model (with recomputed rows) while the
agent refreshes the page. Refresh (`POST /sessions/<id>/car-page`) and interactions send
the car's local input values and radio selections; the bridge overlays them on fresh HTML
before planning the rows, so delivered rows match the visible form state.

### Car template limits

Checked on 2026-12-27 against the Car App Library docs and source; no car run was needed.

| Limit | Value | Source |
|---|---|---|
| `ListTemplate` rows | host limit from `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)`; library default and minimum 6, the host may allow more; the app falls back to 6 | [ConstraintManager](https://developer.android.com/reference/androidx/car/app/constraints/ConstraintManager#CONTENT_LIMIT_TYPE_LIST), `content_limit_list = 6` in [`integers.xml`](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/car/app/app/src/main/res/values/integers.xml) |
| items `ListTemplate.Builder.build()` keeps | 100 (`MAX_ALLOWED_ITEMS`); items past that are dropped | [`ListTemplate.java`](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/car/app/app/src/main/java/androidx/car/app/model/ListTemplate.java) |
| row title | mandatory, up to 2 lines (wrapped or after a line break); no character limit in the library | [Rows design guide](https://developer.android.com/design/ui/cars/guides/components/row), [Row.Builder.setTitle](https://developer.android.com/reference/androidx/car/app/model/Row.Builder#setTitle(java.lang.CharSequence)) |
| row text | optional secondary text, up to 2 lines via `addText`; two strings take one line each, one string wraps to at most 2 lines; longer text is truncated while driving and shown in full only when parked; no character limit | [Rows design guide](https://developer.android.com/design/ui/cars/guides/components/row), [Row.Builder.addText](https://developer.android.com/reference/androidx/car/app/model/Row.Builder#addText(java.lang.CharSequence)) |

The 80/120-character row caps are app budgets, not host limits, and now live only in
`bridge.py` (`CAR_PAGE_ROW_TITLE_MAX`, `CAR_PAGE_ROW_TEXT_MAX`). The bridge also owns the
row budget (`CAR_PAGE_MAX_ROWS = 6`) and delivers the final, host-safe rows in the page
`rows` field (`title`, optional `text`, `action`/`element`/`option`, `enabled`, optional
`image`, `mic`). Every delivered row already fits the 80/120-character budgets. The car
module (`CarPageTemplate.kt`) no longer truncates or drops rows or inputs; it lays the
delivered rows out, wires their actions, and prepends only its own status and
interaction-error rows.

`bridge.py` reserves three rows out of the six-row `ListTemplate` default for the rows the
car appends itself: up to two status rows (`Bridge offline`, `VPN offline`) and one
interaction-error row (`CAR_PAGE_STATUS_RESERVE = 2`, `CAR_PAGE_ERROR_RESERVE = 1`,
`CAR_PAGE_CAR_RESERVE = 3`). The remaining three rows hold the microphone/input rows,
page content and the phone-hint row, planned in that order:

- A single input becomes one `Speak answer` microphone row (`action: speak`, `mic: true`).
- Several inputs become one row per visible input (`action: input`), plus
  `More fields on the phone` with `N more fields · Full page on the phone` when they do
  not all fit; the last visible input keeps `mic: true`.
- Content that does not fit in the remaining rows is replaced by a hint row: the
  fallback title when the page has one, otherwise `More on the phone`, with the phone
  hint as secondary text.
- A page without content allocates the whole three-row budget to its inputs, showing up
  to three input rows (or two inputs plus the summary when there are more).

`ChatHistoryTemplate.kt` still reads its real list limit through `ConstraintManager`;
`CarPageTemplate.kt` uses the 6-row default as a fixed budget.

## Waiting

Measured on the Pi: a short answer without tools 3.3 seconds, an answer with two looks at
the knowledge base about 30 seconds. The bridge submits the prompt and returns a pending
turn once the initial grace has passed, so a long model turn is polled rather than held
open until an HTTP timeout. So the channel does not stay silent, it accompanies:

1. Receipt: "I am looking into it."
2. After about ten seconds, an interim update.
3. The answer, spoken sentence by sentence while the rest is still being produced.

## Sessions

The app is one way into all sessions that exist on the machine. List, create, resume,
delete. In the car without a screen through fixed call-outs ("new session", "continue",
"the third one"), which are caught before the agent.

`GET /sessions` returns a `kind` per session for its list icon: `decision` when the
session has an open decision card, `factory` when its directory is inside the
software-factory workspace, otherwise the opencode agent name when it is one of
`general`, `work` or `factory`, and `general` for unknown or missing values. See
`design.md`.

With `GET /sessions?limit=10&history=5` the bridge includes each session's latest five
messages in the same response. It fetches them concurrently (up to 16 opencode calls) and
caches the preview by the session's opencode `updated` timestamp, holding the whole visible
window of the fetch, so warm loads and a following larger `history` limit skip the history
calls. Blank or generic titles are derived from the first user line in the same
concurrent pool and cached by `updated` too, so they add no serial calls to the list load.
When a blank session gets a content title, the bridge writes it back to opencode with
`PATCH /api/session/<id>` (`{"title": ...}`), once: before patching it reads the session
back and skips a title already set by opencode or the user, the bridge title state returns
the same name from `GET /sessions` at once, and repeated loads skip the PATCH. On the first
prompt of a session created blank, `say` and a card decision write the first user line from
the session history. A session created with an explicit title passes it through on
`POST /api/session` and keeps it settled, so the first message does not replace it.
Sending, answering a decision or deleting a session invalidates both entries of that
session; a late older response cannot overwrite a newer cache entry or refill an
invalidated one.

Chats opened on the phone keep every loaded message and the bridge history hash in a
per-session local cache (`filesDir/chat-cache`), so a long chat opens immediately with
its cached messages, including older pages scrolled back to, scrolled to the newest
message. `GET /sessions/<id>/history/hash` returns a hash of the session's latest fixed
history window (a rolling hash over full message JSON, so in-place assistant updates
change it); when the cached hash still matches, the app makes no history call. When it
changed, `GET /sessions/<id>/history?limit=N&after=<hash>` returns the new hash and only
the newer tail after the cached window, or a `reset` window when the hash is unknown.
Deleting a session from the phone or the car removes its cache file; a corrupt cache or
a failed refresh falls back to loading from the bridge.

Older messages load backwards through opencode's cursor pagination.
`GET /sessions/<id>/history?limit=N&before=<cursor>` uses `order=desc` with
`limit=min(max(N*4,20),200)` on the first page (`before=` empty) and follows
`limit<=200&cursor=<next>` on later pages, without `order`. The response is
`{"messages", "next", "has_more"}` with visible turns oldest first. Raw pages are
consumed whole so `next` stays aligned; when a page starts inside a multi-step assistant
turn, older pages are joined until the turn is complete. Duplicate raw ids across page
boundaries are dropped. `next` and `has_more` are null/false at the start of the session.
`HISTORY_RAW_MAX` is capped at 200 because opencode rejects larger limits. The existing
`?after=<hash>` tail, `/history/hash`, and plain `GET /sessions/<id>/history` routes keep
their old response shapes.

## Bridge object

`bridge.py` keeps its state in a `Bridge` object: the state directory (injected,
default from `AGENT_EVERYWHERE_STATE`), the meta, card, turn and page paths, the
history, title and model caches and the per-session locks. Every HTTP route maps onto
one method (`history_delta`, `say`, `decision`, `pages`, `delete`, ...), and `Handler`
only parses the path and sends the status and JSON back. A test builds
`Bridge(tmp_path)` and calls the use cases directly, without a server thread or a
module reload; the script binds module-level names to one default instance.

## Wire format

`BridgeProtocol` in the shared Kotlin module is the owner of the bridge wire format.
`BridgeProtocolCodec` encodes and decodes `Session`, `Message`, `SessionPage`,
`HistoryUpdate`, `HistoryPage`, `DecisionCard`, `CarPage`, `ModelInfo`, `PendingTurn`
and `Reply`; `BridgeProtocol` holds the Lavish review URL validation and extraction
rules once, and `LavishPages` delegates to them. The fixture set in
`fixtures/bridge/` is read by both `tests/test_project.py` (against the Python bridge)
and the Kotlin tests, so a wire or URL-rule change breaks both sides together.
`HttpBridgeClient` and the chat/model stores delegate wire encode/decode to
`BridgeProtocolCodec`; test fakes move onto it in #216.

## Chat behaviour

Chat behaviour for a session lives in `ChatController` (`shared/src/commonMain/kotlin/.../ChatController.kt`), with no Compose UI. `shared` commonMain depends on `compose.runtime`, and `ChatState` and `ModelPickerFlow` expose snapshot state (`mutableStateOf`); `car` depends on `shared` and therefore also gets `compose.runtime`, without using Compose UI. The controller composes `ChatState` for messages, pending turns, cache and errors with `ModelPickerFlow` for the session model, and owns loading, sending, the pending-turn poll loop (one check per second while a turn runs elsewhere), control-event prompts, older pages, model choice and the reconnect retry on VPN changes. `AeChatScreen` reads the snapshot state directly and calls controller actions; the screen keeps focus, link handling, scroll, layout and gestures, and closes the controller when it leaves composition. The controller also exposes change listeners for non-Compose tests. `ChatState` reports a pending turn before notifying, so the first load starts the poll loop. Chat behaviour tests live with the controller in `commonTest/ChatControllerTest.kt`; the instrumented E2E suite keeps layout, gestures, navigation and screen wiring.

The hash window and its cursor rules live in `HistoryWindow` in `bridge.py`: canonical
window hash, sliding boundary match, unchanged/tail/reset documents and assistant-turn
alignment. The HTTP routes only parse `limit` and `after` and send the returned document.
Fixed raw-message boundary cases live in `tests/fixtures/history_window.json`; the Python
tests check `HistoryWindow` against them and the Kotlin tests read the same fixture.
On the client `HistorySync.apply(update, cache)` owns the delta/reset window rules and the
message merge math; `ChatState` and the cache call it.

## Building blocks

| Block | Where | Language |
|---|---|---|
| Bridge | Pi | Python, standard library |
| App for phone and desktop | device | Kotlin, Compose Multiplatform |
| Car module | device | Kotlin, Android for Cars App Library |
| Recognition | Pi | Vosk, German model |
| Voice | Pi | Piper, German voice |

The car module cannot be shared: Android Auto only allows Google's template UI, and that
exists only for Android. The shared UI is therefore the one for phone and desktop; the car
gets its own small view against the same HTTP interface.
