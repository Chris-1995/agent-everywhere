# opencode service and bridge API

## opencode service

Runs on `127.0.0.1:49374`. `/api/...` needs a login; `opencode api` carries it and costs
0.4 to 0.5 s per call. `GET /openapi.json` is the truth.

- `POST /api/session` with `{"title","agent","location":{"directory"}}` creates a session
  (0.5 s). `location` defaults to the server's working directory, so pass an absolute
  `directory` to choose the project. `GET /api/session` lists across all projects unless
  filtered by `project` or `directory`.
- `GET /api/session`, `GET /api/session/<id>`, `DELETE /api/session/<id>`.
- `POST /api/session/<id>/prompt` with `{"text"}` (0.45 s) stores the user message and starts
  the turn; the response is the stored user message, not the answer.
- `POST /api/experimental/session/<id>/wait` blocks until the agent is idle (0.44 s when
  already idle, 1.13 s for a short turn, 8.5 s for a turn with `sleep 5`).
- `GET /api/session/<id>/message?order=asc&limit=50` returns the history. User messages have
  `type: "user"` and `text`. Assistant messages have `content[]`: parts of `type` `reasoning`,
  `text`, `tool`; the answer is the join of `text` of the parts with `type == "text"`.
  While a turn is still running the same call already returns the assistant message with a
  growing `content[type=text].text` (`time.completed` still null), so the bridge polls it
  (text parts only) for the live turn preview and writes the turn file only when the
  partial text changes; `GET /api/event` also exposes
  `session.text.started`, `session.text.delta` and `session.text.ended`, but no SSE path is
  used. Tool parts carry `name`, `state.status` (`streaming`, `running`, `completed`,
  `error`) and `state.input` (`command` for shell, `code` for execute, `path` for
  read/edit, search query); the bridge exposes the latest tool as `activity`
  (`tool`, `label`, `status`, truncated `input` at most 3 lines; fallback skips
  output/content/error keys) in pending turn responses and on completed history
  messages, ignoring reasoning and tool output.
- `GET /api/session/<id>/message?type=idle&limit=1` gives the idle message with
  `time.created` and `outcome` (`succeeded`, `failed`, `interrupted`).
- `POST /api/session/<id>/generate` is transient, writes nothing into the history, and
  returns an empty `data.text` whenever the model calls a tool. Do not use it for a turn.
- `time.busy` is an epoch-ms timestamp of the last run's start, never cleared. Use `wait`,
  `time.idle` or the idle message instead.
- `opencode run` takes about 40 s to start; not a path for speech.
- `GET /api/model?location[directory]=<dir>&types=chat` lists the chat models for that
  project (0.7 s; 407 on 2026-12-21 for `/home/pi/code`, 405 active and 2 beta). Without
  `location` it answers for the server's working directory and can be empty. Each entry
  has `id`, `providerID`, `name`, `variants` (`{"id","settings"}[]`) and `enabled`.
  `GET /api/model/default?location[directory]=<dir>` returns the default `Model.Info`.
- Session model: `GET /api/session/<id>` carries `model` as
  `{"id","providerID","variant"}` or `null`; there is no `GET /api/session/<id>/model`.
  `POST /api/session/<id>/model` with `{"model":{"id","providerID","variant"}}` returns
  204 and stores variant `"default"` when it is omitted. Missing `providerID` returns
  400, but opencode accepts and stores an unknown model id or variant id, so the bridge
  validates against the model list.
- The CLI writes its status line (`HTTP 404 Not Found`) to stderr; a client must read stderr
  and the exit code. Issue #7 fixes this in the bridge.

Measured on the Pi (2026-12-08): prompt 0.47 to 0.50 s (2.31 s on a fresh session), history
0.44 to 0.56 s, wait 0.44 s idle / 1.13 s short turn, end-to-end short turn 2.48 s, a
knowledge-base question about 30 s.

## Bridge (`bridge.py`, Python standard library, port 8787)

State lives under `~/.local/share/agent-everywhere/` (override with
`AGENT_EVERYWHERE_STATE`); one JSON file per session holds the channel card under `meta/`,
one holds the decision card under `cards/`, and one holds the Lavish page list under
`pages/`. New sessions target
`AGENT_EVERYWHERE_SESSION_DIRECTORY` (default `/home/pi/code`; the service unit sets it
explicitly), sent as `location.directory` on `POST /api/session` so creation does not
inherit the bridge's working directory. Listing stays global across OpenCode projects.

Existing routes:

- `GET /health`
- `GET /models` returns `{"models":[{"id","providerID","name","variants","enabled",...}]}`
  for `SESSION_DIRECTORY` from opencode `GET /api/model?location[directory]=...&types=chat`,
  chat entries only, `variants` as the list of variant ids and `capabilities` when
  present. The list is cached in memory per directory for `MODEL_CACHE_TTL` (60 s) and
  errors are not cached; an unreachable `opencode` binary or `OSError` maps to 503 with
  an `error` text, opencode errors keep their status.
- `GET /sessions/<id>/model` reads `GET /api/session/<id>` and returns the flat
  `{"id","providerID","variant"}`. A `model: null` falls back to
  `GET /api/model/default` for the session's location directory, using
  `experimental.defaultVariant` or `"default"`. Opencode errors keep their status with
  `error` text.
- `POST /sessions/<id>/model` takes `{"model":{"id","providerID","variant"}}` (`variant`
  optional string), validates the body shape (400), checks the model exists in the cached
  chat list for `SESSION_DIRECTORY` and that the variant is `"default"` or one of the
  model's variants (400 for unknown model or variant), proxies `POST
  /api/session/<id>/model` and returns 200 with the flat model ref (`variant` `"default"`
  when omitted). Opencode errors keep their status with `error` text.
- `GET /sessions?limit=N`; each item has `id`, `title`, `agent`, `kind`, `updated`,
  `channel`, `page` (latest Lavish review URL or `null`) and `pages` (all page entries
  with `url`, `title`, `updated`). Lavish URLs are extracted from session message text;
  `POST /sessions/<id>/page` adds or updates a stored entry. Blank-title history lookups
  for the title fallback run in a parallel pool
  with up to 5 workers, no sequential per-session title loop. `kind` is `decision` when an open card exists, `factory` when
  `location.directory` lies under the software-factory workspace
  (`/mnt/oc-storage/factory`, override `SOFTWARE_FACTORY_WORKSPACES`), else the
  opencode `agent` name when it is one of `general`, `decision`, `work`, `factory`,
  else `general`.
  A blank opencode title stays empty (no `(untitled)` or `Voice session` placeholder);
  stored generic titles (`Voice session`, `Voice chat`, trimmed and case-insensitive) are
  treated as blank, and if opencode leaves the title blank after the first user message,
  the bridge derives the title from the first non-empty user line (context card stripped,
  at most 60 chars). Derived titles are fetched concurrently in `session_overview()`
  alongside previews and cached in memory keyed by `updated`, with the same staleness,
  invalidation and prune rules as the preview cache. The bridge writes a derived title
  back to opencode with `PATCH /api/session/<id>` (`{"title": ...}`): before patching it
  reads `GET /api/session/<id>` and skips when opencode already has a non-generic title,
  so a title set by opencode or the user is never overwritten. Per-session title state
  lives in one `_TITLE_STATE` map (`pending`, `settled`, `title` fallback), set by blank
  or explicit `POST /sessions` and blank list entries, pruned against the full opencode
  session list next to the title cache. The fallback title makes `GET /sessions` return
  the same name at once; `say` and `decision` write the first user line from the session
  history on a pending session, and a settled title is never patched again. `POST
  /sessions` with a non-empty title passes it through and stores it as settled.
  Optional `history=K` (default 0, non-numeric returns 400) adds `messages` (latest K
  oldest-first) to every item. The bridge fetches those histories concurrently (up to 16
  workers) and caches each preview in memory keyed by the session's opencode `updated`
  timestamp and `K`; the cache stores the whole visible window of the fetch (plus a
  complete flag when the raw window was not truncated) and serves larger `K` from it, so
  the cold-list scan and the phone's following `history=5` make one history call per
  session; `say`, `decision` and `delete` invalidate the session entry, a late
  older/invalidated fetch is ignored, and the cache is pruned to the sessions in the
  current list. Measured on the Pi with
  `python3 tools/session_load_timing.py` (mocked 0.47 s opencode call, 10 sessions,
  2026-12-20): list + 10 serial `/history` 5.26 s (blank titles 5.76 s), aggregate cold
  0.95 s / warm 0.48 s (blank titles cold 1.42 s, warm 0.48 s), phone two-phase list +
  aggregate cold 1.42 s (blank titles 1.92 s). With `--blank-titles` the serial-histories
  row is the current bridge's list (which derives titles concurrently) plus serial
  `/history` calls, not the old serial-title path. `tests/test_project.py` runs the
  harness with a shorter delay as a regression check. `session_title()` returns the stored
  title, the pending fallback or a derived title and is used by `list_sessions()`;
  `_stored_title()` filters generic placeholders and `_derive_title()` reads the first
  user line.
- `POST /sessions` with `{"title","channel","device","agent"}`; returns `{"id": <new id>}`.
  A blank title stays empty so opencode titles the session from the conversation (no
  `Voice session` fallback), a missing agent defaults to `general`; the channel is stored
  only when `channel` is set. A non-empty title is passed through to opencode and cached
  as a settled bridge fallback, so the first message does not replace it. Creation sends the configured
  `location.directory` (`AGENT_EVERYWHERE_SESSION_DIRECTORY`, default `/home/pi/code`).
- `GET /sessions/<id>/channel`, `POST /sessions/<id>/channel`
- `POST /sessions/<id>/say` with `{"text"}`; prepends the context card and posts to
  `/api/session/<id>/prompt`, then waits in a background thread with
  `/api/experimental/session/<id>/wait` (subprocess timeout 120 s, retried while it times
  out) and reads `/api/session/<id>/message?order=asc&limit=50`. The turn is saved under
  `turns/<id>.json` in the state directory. When it finishes within `TURN_GRACE` (1 s) it
  returns `{"accepted": true, "answer": "...", "time": <assistant message time>, "user":
  {"text", "time", "id"?}}` with the assistant text parts after the user message joined in
  order, reasoning dropped. `user.text` has the context card prefix stripped and `user.id`
  carries the opencode user message id when present. `time` is the last
  positive integer `_message_time` among assistant messages, or 0 when none exists.
  Otherwise it returns 202 `{"accepted": true, "pending": true, "turn": "<id>", "partial":
  "<text so far>", "user": {"text", "time", "id"?}}`; `GET /sessions/<id>/turn?turn=<id>` (or
  `/sessions/<id>/turn/<id>`) returns 202 with the current `partial` while pending and the
  same 200 answer object once done, and restarts the monitor for a pending turn saved before
  a bridge restart. The background monitor starts a poll thread (`PARTIAL_POLL`, 0.5 s)
  that reads the anchored turn history and stores text parts only in `partial`; reasoning
  and tool parts never enter it. Done and failed turns clear `partial`, and the done/failed
  response shapes stay unchanged. Failed, timed-out or
  interrupted turns return 502 with an `error` text. A second `say` while a turn is
  pending is forwarded to opencode, which steers or queues it into the running turn
  (`delivery: "steer"` by default); the bridge keeps its one turn and answers 202 with
  that turn plus `user_id` (the opencode user message id, which is also the inbox item
  id), so every client polls the same run to its end and can match a cancelled inbox
  row to the in-flight send. Only a prompt that waits
  more than `TURN_LOCK_WAIT` (10 s) for the turn lock gets 409 with `{"accepted": false,
  "error": "a turn is already running in this session"}`. A replaced turn stays readable
  for its pollers: `set_turn` archives the previous turn under
  `turns/archive/<session>/<turn id>.json` and `GET .../turn?turn=<id>` serves it for
  `TURN_ARCHIVE_TTL` (1 h) after a newer turn took over, so a send accepted with 202 is
  not lost to a 404 when another prompt starts meanwhile. The answer is anchored on the returned
  user message `id` (falling back to the start time, never the whole history). Client
  disconnects during a response are swallowed (`BrokenPipeError`, `ConnectionResetError`),
  and the server `handle_error` ignores them instead of printing a traceback.
- `POST /sessions/<id>/page` with `{"url", "title"}` validates an `http(s)` Lavish review
  URL (`:4387/session/<key>`, key letters/digits/hyphens, so Markdown-wrapped URLs are
  rejected) and stores or updates it under `pages/<id>.json` as a list of `url`, `title`,
  `updated` entries (`updated` in epoch milliseconds, matching opencode message times);
  an invalid URL returns 400. Re-posting or re-seeing a URL moves it to the end with the
  newer timestamp while keeping a stored title. Returns the latest `page` URL and the
  `pages` list.
- `DELETE /sessions/<id>`; removes the session and its channel, card, turn and page files.
- `POST /sessions/<id>/audio` (car voice upload, #166): raw 16 kHz mono signed-16-bit
  little-endian PCM body (`Content-Type: audio/l16;rate=16000;channels=1`), WAV
  (`audio/wav`) or multipart, capped at `AUDIO_MAX_BYTES` (16 MB). The bridge wraps and
  splits the PCM into 60 s chunks, transcribes each chunk (OpenCode Go, 120 s timeout
  per chunk) and then runs the joined transcript through the same turn pipeline as
  `/say`; while a turn is pending it steers into that turn, and the response shape is
  identical (200 answer or 202 pending turn polled via
  `/sessions/<id>/turn`). Transcription runs before the turn lock is taken, so only the
  prompt/start step is serialized with `/say`; an already busy turn lock is still
  rejected with 409 before transcribing. Query parameters are ignored. Errors: 400
  empty/invalid body or unsupported type, 413 oversize, 409 turn lock, 502/503/504
  transcription failures.
- `GET /sessions/<id>/history?limit=N` (default 50) returns the latest N **visible**
  chat messages oldest first as `{"messages": [{"role","text","time","id"?}]}`; each turn
  carries the opencode message `id` of its user message or the first assistant step when
  present, assistant entries include `agent` when opencode provides it, and any message
  whose text contains
  a Lavish review URL (`:4387/session/<key>`, Markdown backticks/asterisks/underscores
  and trailing punctuation ignored) gets a `page` URL field (the latest URL in
  that message). Messages without a Lavish URL keep the old shape; turn responses carry
  the same `page` field on the answer and on `user` when present. Extraction uses every
  message returned by a history fetch, not only the visible slice, including
  `/history/hash`, `/history?after=<hash>` (tail and reset) and older pages via
  `/history?before=<cursor>`; a cold `GET /sessions` scans each session's latest window
  once per `updated` timestamp to remember pages (bound:
  the fetched window, at least 20 raw messages). A finishing turn monitor records the
  answer's pages only when `_update_turn` still finds its turn file, so deleting a session
  with a pending turn does not recreate `pages/<id>.json`. The bridge fetches a bounded raw
  window from `/api/session/<id>/message?order=desc&limit=M` (`M` starts at
  `max(4*N, 20)`, capped at 200, and doubles only while fewer than N visible messages
  result, dropping a leading assistant fragment if the window starts mid-answer).
  Consecutive assistant raw messages are steps of one answer and join into one assistant
  message; blank assistant steps (tool/reasoning only) do not create or consume a
  message. A turn's user text has the context card prefix stripped. Assistant text is the
  join of `content[].text` for parts with `type == "text"`; other part types are dropped.
  Errors from opencode keep their status. Session previews (`?history=K`) use the same
  `recent_messages()` path and cache.
- Older history pages: `GET /sessions/<id>/history?limit=N&before=<cursor>` returns
  `{"messages", "next", "has_more"}` with visible turns oldest first. A blank `before=`
  starts at the newest page with `order=desc&limit=min(max(N*4,20),200)`; later pages
  call `limit<=200&cursor=<before>` without `order`. Raw pages are consumed whole, a
  leading assistant turn crossing a raw boundary pulls older pages until the turn is
  whole, duplicate raw ids across pages are dropped, and `next`/`has_more` are
  null/false at the start of the session. Returned messages carry the same `page` field
  and remember their Lavish URLs under the page generation, like the other history paths. `HISTORY_RAW_MAX` is capped at 200 (opencode
  rejects larger limits). Plain `/history`, `?after=<hash>` and `/history/hash` keep
  their old response shapes.
- `POST /sessions/<id>/card` stores the posted card JSON under `cards/<id>.json`. The body
  must be a JSON object with a `questions` list, else 400. Returns the stored card.
- `GET /sessions/<id>/card` returns the stored card as JSON, gzip-encoded with
  `Content-Encoding: gzip` when `Accept-Encoding` contains `gzip`. Missing or closed card
  returns 404.
- `POST /sessions/<id>/decision` with `{"question","option","end"}` answers a stored card.
  Missing or closed card returns 404; unknown question or option returns 400. The first
  answer per question wins and is stored as `answers: {questionId: optionId}` in the card
  file. A new answer posts a prompt to `/api/session/<id>/prompt` with the channel's
  context card in front of `Decision: <question label>: <option label>`. The same answer
  returns 200 without a prompt; a different option returns 409; both post nothing.
  A new answer also needs the session's turn lock shared with `say`: while a `say` turn
  runs the decision returns 409 `{"accepted": false, "error": ...}` and leaves the card
  unchanged.
  `end: true` closes the card after the answer, so later `GET .../card` and decisions
  return 404. Card writes and answer updates are serialized by a per-session card lock
  and written atomically (temp file plus `os.replace`). Malformed request bodies (not a
  JSON object, bad `Content-Length`) and a non-numeric `limit` on `/sessions` or
  `/history` return 400 instead of closing the connection.

- User text returned by `say` and `history` has the internal `[context card ...]` prefix
  stripped; opencode still stores the card in front of the prompt.
- `say` and audio prompts share a per-session turn lock held while a prompt starts: a
  second `POST /sessions/<id>/say` or `/audio` waits for it (up to 10 s) and is then
  forwarded into opencode's inbox (opencode decides steer or queue) instead of 409, and a new
  `POST /sessions/<id>/decision` answer while a turn runs still returns 409
  `{"accepted": false, "error": ...}`. Every prompt
  send on a session shares the same turn lock. The answer is anchored on the prompt
  response's user message id (falling back to the start time, never the whole history).
- `GET /sessions/<id>/inbox` mirrors opencode's undelivered prompts as
  `{"items": [{"id", "text", "delivery"}]}` (from `/api/session/<id>/inbox`); only
  user entries with text are listed (synthetic, compaction and move entries are
  skipped) and the internal `[context card ...]` prefix is stripped from the text.
  Successful responses are cached per session for `INBOX_CACHE_TTL` (2 s) and
  invalidated on prompt send, cancel, turn finish and delete, so polling clients
  and a finishing burst share one opencode call. `DELETE /sessions/<id>/inbox/<item>`
  cancels one, invalidates the cache and returns `{"cancelled": true}`. Both pass
  opencode's status through on failure.
- Card writes and channel meta writes are atomic (temp file + `os.replace`); card read,
  decision prompt and card write hold a per-session card lock so concurrent answers to one card
  are not lost, and a decision prompt also takes the session turn lock. `POST
  /sessions/<id>/decision` and `POST /sessions/<id>/card` share that card lock.
- Malformed requests return 400: non-object JSON bodies, invalid `Content-Length`,
  non-numeric `GET /sessions?limit=`, like the history route.
- Chat history hash (#107): `GET /sessions/<id>/history/hash` returns
  `{"hash": "<rolling>"}` over the latest fixed history window (`HISTORY_HASH_LIMIT`,
  100 messages) of canonical full message JSON, so in-place assistant text/time updates
  (`content`, `time.completed`/`streamed`, same id and `time.created`) change the hash.
  The hash is a double polynomial rolling hash over per-message SHA-256 digests, with
  precomputed prefix hashes and powers, so checking one candidate window boundary costs
  O(1); a hash miss on a 200-message fetch scans the lookback without a multi-second
  SHA-256 re-hash per boundary.
  `GET /sessions/<id>/history?after=<hash>&limit=N` hashes the same fixed window and
  returns `{"changed": false, "hash", "messages": []}` when the hash still matches,
  `{"changed": true, "hash", "reset": false, "messages": [...]}` with the full tail after
  the cached window, or `reset: true` with the latest `N` visible messages when the hash
  is unknown. For an after-hash request the bridge fetches up to `HISTORY_HASH_FETCH`
  raw messages (the canonical 100 plus up to 100 lookback, `HISTORY_HASH_FETCH = 200`)
  and matches the cached hash
  against windows ending at each newer boundary, so a long session whose 100-message
  window slid still returns only the new tail instead of resetting. A matched tail is
  returned whole, never cut to `N`, so the client cannot skip messages while advancing its
  hash. Tail and reset follow the #105 visible rules: assistant runs join, a reset
  window drops a leading partial assistant fragment, an assistant run is included whole
  when the cached prefix ends mid-answer, and `limit=0` returns empty `messages`. An
  explicit empty `after=` is the unknown-hash reset request, so the client's first open
  without a cached hash gets the window and its hash in one request. Without `after` the
  route keeps the legacy `{"messages": [...]}` shape. The client uses the hash to avoid
  any `/history` call when nothing changed. The window hash, boundary matching and delta
  documents live in one `HistoryWindow` class in `bridge.py`; the routes only parse query
  parameters and send the returned document. Raw-message boundary fixtures are checked in
  at `tests/fixtures/history_window.json` for both the Python and Kotlin tests.
- `tools/mcp` `read_knowledge` serves only `docs/**.md` and `.factory/knowledge/*.md`.

Exposure: inside the tailnet at `https://opencode-server.tail310833.ts.net:8445` via
`tailscale serve`; no extra login. Port 8443 belongs to the Bewerbungen downloads. The
`agent-everywhere.service` unit keeps the bridge running on the Pi; its file is
`deploy/agent-everywhere.service` in the repo and is installed as
`/etc/systemd/system/agent-everywhere.service`.

- Car Lavish page model (#143): `GET /sessions/<id>/car-page[?url=<lavish-url>]`
  fetches the latest (or named) stored Lavish page, reads the artifact HTML from
  `LAVISH_STATE_FILE` (default `/mnt/oc-storage/lavish/state/state.json`, falling back
  to HTTP), and converts it with `lavish_html_to_car_page` to a conservative model:
  `{"url","title","blocks","rows","fallback","phone_hint"}`. `rows` are the final,
  host-safe display rows (titles ≤80, texts ≤120, `action`/`element`/`option`,
  `enabled`, `image`, `mic`) within the six-row `ListTemplate` budget after reserving
  three rows for car-added status/error rows; the bridge also emits microphone/input
  rows and `More on the phone` / phone-hint rows there. Supported blocks are `text`
  (with optional `heading`), `rows`, `radio` (options with `selected`), `buttons`
  (`items` with `enabled`), `input` (value/placeholder/multiline) and `image`
  (absolute URL + alt). Unsupported visual tags (`table`, `svg`, `canvas`, `video`,
  `audio`, `iframe`, `select`, …) are skipped and summarized in `fallback` with
  `phone_hint = "Full page on the phone"`; scripts/styles/head never render and
  long text is bounded (`CAR_PAGE_TEXT_MAX = 240`, `CAR_PAGE_HTML_LIMIT = 1000000`).
  `POST /sessions/<id>/car-page` accepts `{"url"?, "inputs": {id: value},
  "radios": {groupId: optionId}}`, overlays the car's local form values on the fresh
  HTML before recomputing `rows`, and returns the same model (used by the refresh
  loop so local form state and delivered rows stay in sync). `POST
  /sessions/<id>/page/interaction` takes `{"url"?, "element", "action" (tap|
  button|select|input|submit), "value"?, "inputs"?, "radios"?}`, validates against the
  page, applies the local form overlay and then the selected/value overlay, queues a
  Lavish prompt (`tag: car-interaction`, element target) at
  `POST <lavish-origin>/api/<key>/prompts` for the agent, and returns the updated
  model with recomputed rows. Interactive blocks/buttons/options carry the
  enclosing form/fieldset/heading as `context` and an actual CSS `selector` only when
  it identifies exactly one element in the artifact; prompts and target labels include
  the context (so repeated `name="note"` fields and `Antwort vormerken` buttons say
  which question they belong to), and a synthetic model id is never sent as `#id`.
  A matched artifact iframe whose fetch fails (409 expired, URLError, empty or
  `Artifact load expired` body) raises `RuntimeError` (502) instead of returning the
  Lavish chrome page. The prompt POST sends `Origin: <lavish-origin>`
  because Lavish rejects prompt submissions without a same-origin Origin header (403).
  Unknown elements/actions/options/disabled buttons return 400; a missing page returns
  404; Lavish or fetch failure returns 502. When radio options, buttons or list items are
  capped (`CAR_PAGE_MAX_OPTIONS = 4`, `CAR_PAGE_MAX_ROWS = 6`), the dropped items are
  named in `fallback` (`more radio options`, `more buttons`, `more list items`) so the
  car still shows the phone hint. The agent updates the artifact asynchronously; the car
  input screen shares the page state with its parent, hands the updated model back and
  the parent skips the immediate ON_START reload so the submitted value is not
  overwritten by the old artifact HTML.

## Bridge object and tests

`bridge.py` keeps its state in a `Bridge` object: the injected state directory
(default `AGENT_EVERYWHERE_STATE`), the `meta/`, `cards/`, `turns/` and `pages/` paths,
the history, title and model caches and the per-session locks. HTTP routes map onto
methods (`history_delta`, `say`, `decision`, `pages`, `delete`, `turn`, `card`, ...);
`Handler` only parses the path and sends status and JSON. `ThreadingHTTPServer` carries
the `Bridge` for its handlers (`bridge=` argument). A test builds `Bridge(tmp_path)` and
calls the use cases synchronously, with no server thread and no module reload; the
`_load_bridge` helper in `tests/test_project.py` returns a fresh `Bridge` over a temp
dir and imports the module once. Module-level names such as `get_pages` or
`_HISTORY_CACHE` are forwarded to one default instance by the module `__getattr__`.

- Voice messages (#166): `POST /sessions/<id>/audio` takes raw 16 kHz mono signed-16-bit
  little-endian PCM (`audio/l16`), WAV (`audio/wav`) or multipart, capped at
  `AUDIO_MAX_BYTES` (16 MB). It wraps and splits the PCM with `wave`
  (`AUDIO_CHUNK_SECONDS`, 60 s), transcribes each chunk through OpenCode Go chat
  completions (`GO_INFERENCE_URL`,
  `https://opencode.ai/inference/go/openai/v1/chat/completions`) with the audio-capable
  model `opencode-go/mimo-v2.6-flash` (`AUDIO_MODEL`), an `input_audio` part
  (`format: wav`), the German transcription instruction and the Go-required
  `x-opencode-session` header. The joined transcript runs through the same turn pipeline
  as `/say` (`Bridge._say_locked` for a new turn, `Bridge._deliver_prompt` to steer
  into a pending one), so the response and turn polling are identical. The key comes
  from `OPENCODE_GO_API_KEY` or the opencode SQLite credential `opencode-go`
  (`~/.local/share/opencode/opencode.db`); the service unit reads
  `/etc/agent-everywhere.env` optionally (`EnvironmentFile=-`). Audio is never written to
  state or history. The upload requires `Content-Length`; an oversize body is drained
  before the 413 so the client is not left with a broken pipe. Errors: 503 (no key),
  400 (empty/invalid body or unsupported content type), 413 (oversize), 409 (turn lock),
  502 (Go error), 504 (timeout). The Go endpoint is only faked in tests.

## Session run tree (#203)

`GET /sessions?limit=N` (and `?history=K`) includes `parent_id` (opencode
`parentID`, or null), `status`, `children_running` (count of direct child sessions
whose status is `running`) and `children_count` (all direct children) on every session
item. Children stay in the list. The bridge reads all opencode sessions in one call
(`GET /api/session?limit=2000`, following `cursor.next` if full) so children of older
runs beyond opencode's default newest-50 window are found; it still returns only the
newest `limit` sessions. A list without `history` stores that snapshot for
`SESSION_SNAPSHOT_TTL` (3 s); the phone's following `?history=K` request reuses it, so
one refresh pays one opencode list call. Status: `failed` from the failed/interrupted/
error idle outcome; `running` when `time.busy` is set and `time.idle` is missing or
`busy > idle`; else `done`. No `GET /api/session/active` call is made: the busy/idle
rule also covers factory runs started with `opencode run --standalone`, which never
appear in the active map.

`GET /sessions/<id>` returns one session detail built through `_session_item`:
`{"id","title","agent","kind","updated","channel","parent_id","status",
"children_running","children_count","tool_calls":[...]}` (children fetched with the
`parentID` filter like the tree).
`GET /sessions/<id>/tree` returns the run tree rows immediately:
`{"session": <session item>, "children": [<session item>...], "depth_limit": 1}`.
Children are fetched with `GET /api/session?parentID=<id>&limit=200`, so they work
even when they are not in the list; the tree stops at direct children (depth limit 1).
Blank parent/child titles are derived through `session_title` concurrently in a small
pool (up to 5 workers) like `list_sessions`, not one after another, so non-blank stored
titles need no history call and blank ones do not serialize; no shell-call history is
fetched by `/tree`.
`GET /sessions/<id>/tools` returns `{"tool_calls":[...]}` for one session; the phone
tree loads it lazily per visible row. `tool_calls` are shell/bash tool parts from the
session message history (newest window, oldest-first) that are still running/streaming
or ran at least `SHELL_LONG_RUNNING_MS` (5000 ms, `time.ran` to `time.completed`):
`{"id","tool","command","status","output","time"}`. Output comes from `state.output`/
`stdout`, text parts of `state.content`, or `state.error`; `time` is the tool part's
`time.created`. `tools/session_load_timing.py` seeds a running child of `ses_0` and
asserts the two-phase load makes one list call and no active-map call.
