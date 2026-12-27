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

No vendor in between, no eight-second limit, no cloud that sees the audio.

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
extracted entries, newest last) per session. Chat messages whose text contains a Lavish URL carry an
extra `page` field next to `role`, `text` and `time`; messages without one keep their
old shape. Turn responses carry `page` on the answer when it contains a URL and on the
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
a hint that the full page is on the phone; row/text limits keep the view within the
host's list limits. The bottom `Speak answer` microphone row opens the speech-first
`SearchTemplate` (keyboard off by default), and each interaction is posted back via
`POST /sessions/<id>/page/interaction`, which validates the element, queues a Lavish
prompt for the agent and returns the updated model while the agent refreshes the page.

### Car template limits

Checked on 2026-12-27 against the Car App Library docs and source; no car run was needed.

| Limit | Value | Source |
|---|---|---|
| `ListTemplate` rows | host limit from `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)`; library default and minimum 6, the host may allow more; the app falls back to 6 | [ConstraintManager](https://developer.android.com/reference/androidx/car/app/constraints/ConstraintManager#CONTENT_LIMIT_TYPE_LIST), `content_limit_list = 6` in [`integers.xml`](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/car/app/app/src/main/res/values/integers.xml) |
| items `ListTemplate.Builder.build()` keeps | 100 (`MAX_ALLOWED_ITEMS`); items past that are dropped | [`ListTemplate.java`](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/car/app/app/src/main/java/androidx/car/app/model/ListTemplate.java) |
| row title | mandatory, up to 2 lines (wrapped or after a line break); no character limit in the library | [Rows design guide](https://developer.android.com/design/ui/cars/guides/components/row), [Row.Builder.setTitle](https://developer.android.com/reference/androidx/car/app/model/Row.Builder#setTitle(java.lang.CharSequence)) |
| row text | optional secondary text, up to 2 lines via `addText`; two strings take one line each, one string wraps to at most 2 lines; longer text is truncated while driving and shown in full only when parked; no character limit | [Rows design guide](https://developer.android.com/design/ui/cars/guides/components/row), [Row.Builder.addText](https://developer.android.com/reference/androidx/car/app/model/Row.Builder#addText(java.lang.CharSequence)) |

The 80/120-character row caps in `bridge.py` and `CarPageTemplate.kt` are app budgets,
not host limits. `ChatHistoryTemplate.kt` already reads the real list limit through
`ConstraintManager`; `CarPageTemplate.kt` uses the 6-row default as a fixed cap.

`CarPageTemplate` adds its own rows around the page content: up to two status rows at
the top (`Bridge offline`, `VPN offline`), one extra interaction-error row when an
error is shown, the input area, and one phone-hint row when the page has a fallback or
content was pruned. The rows reserved for the microphone/status rows depend on the page:

- Single input: exactly 1 input row (`Speak answer`), with or without page content.
- Several inputs on a page with content: the input area takes at most 2 rows (1 input
  row plus `More fields on the phone`) when no status row is present, because
  `CAR_PAGE_CONTENT_RESERVE = 4` leaves `budget - 4` = 2 of the 6 rows. With 1 or 2
  status rows the remaining budget is 5 or 4, so the reserve shrinks to `budget - 1` and
  the input area takes 1 row (with `N more fields` in its detail). Status rows take
  0-2 rows, so microphone and status together reserve 2-4 rows here; the remaining
  2-4 rows hold page content and the optional phone hint.
- Several inputs on a page without content (a pure form page, e.g. from
  `lavish_html_to_car_page`): `hasContent = false`, so `contentReserve = 0` and the input
  area may use all `6 - statusRows.size` rows, up to 6 with no status rows (6 inputs, or
  5 input rows plus `More fields on the phone` with more than 6 inputs), 5 with one
  status row, and 4 with two status rows. There is no fixed microphone/status reserve in
  this case beyond the 0-2 status rows and the input area's own rows (1 for a single
  input up to 6 - status rows for several).

`bridge.py` currently keeps at most 5 rows per `rows` block (`CAR_PAGE_MAX_ROWS = 5`),
which assumes one reserved row and is too tight for a multi-input page; #219 makes the
bridge deliver the final rows and removes the car-side truncation.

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

## Chat behaviour

Chat behaviour for a session lives in `ChatController` (`shared/src/commonMain/kotlin/.../ChatController.kt`), free of Compose. It composes `ChatState` for messages, pending turns, cache and errors with `ModelPickerFlow` for the session model, and owns loading, sending, the pending-turn poll loop (one check per second while a turn runs elsewhere), control-event prompts, older pages, model choice and the reconnect retry on VPN changes. State changes are forwarded to its change listeners instead of a revision counter. `AeChatScreen` remembers the controller per session, subscribes to its change listeners for recomposition, calls its actions and `close()` when the controller is replaced or leaves composition, and keeps layout, focus, link handling, scroll and gestures. `ChatState` reports a pending turn before notifying, so the first load starts the poll loop. Chat behaviour tests live with the controller in `commonTest/ChatControllerTest.kt`; the instrumented E2E suite keeps layout, gestures, navigation and screen wiring.
The hash window and its cursor rules live in `HistoryWindow` in `bridge.py`: canonical
window hash, sliding boundary match, unchanged/tail/reset documents and assistant-turn
alignment. The HTTP routes only parse `limit` and `after` and send the returned document.
Fixed raw-message boundary cases live in `tests/fixtures/history_window.json`; the Python
tests check `HistoryWindow` against them and the Kotlin tests read the same fixture.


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
