# Interface of the opencode service

The service runs on `127.0.0.1:49374`. It requires a login: a `curl` to `/api/...` gets 401.
The command `opencode api` brings the login along and is the way the bridge uses.

## Calls that carry

| Call | Effect | Measured |
|---|---|---|
| `GET /api/session` | all sessions with title, agent, time | 0.47 s |
| `POST /api/session` | create a session, `{"title","agent","location":{"directory"}}`; `location` defaults to the server's working directory | 0.5 s |
| `GET /api/session/<id>` | one session with state (`time.busy`) | 0.4 s |
| `PATCH /api/session/<id>` | update the session, e.g. `{"title"}` | not measured |
| `GET /api/session/<id>/message` | history of the session | 0.4 s |
| `POST /api/session/<id>/prompt` | put a sentence into the session, `{"text"}` | 0.45 s |
| `POST /api/session/<id>/generate` | produce an answer, `{"prompt"}`, blocks | 71 s (!) |
| `POST /api/session/<id>/interrupt` | cancel a running answer | not checked |
| `DELETE /api/session/<id>` | delete the session | under 1 s |
| `GET /api/model?location[directory]=<dir>&types=chat` | chat models for a directory, with `id`, `providerID`, `name`, `variants`, `enabled` | 0.7 s |
| `GET /api/model/default?location[directory]=<dir>` | default model when a session has no explicit selection | not measured |
| `POST /api/session/<id>/model` | switch the session model, body `{"model":{"id","providerID","variant"}}` | under 0.5 s |
| `GET /openapi.json` | the service's own interface description | 152 paths |

The full description is available at any time with `opencode api GET /openapi.json` and is
the truth, not this file.

## Pitfalls

**`POST /api/session` inherits the server's working directory unless told otherwise.**
A session created without `location` lands in the project of whatever directory the
`opencode` process runs in, which may be a different project than the one the owner
views. Pass `"location": {"directory": "<absolute path>"}` to create it in the intended
project. `GET /api/session` lists sessions across all projects unless filtered by
`project` or `directory`.

**Session titles can be written back with `PATCH`.** A session created with an empty
title stays empty until a message arrives; the bridge derives the content title from the
first user line (context card stripped, at most 60 chars), reads `GET /api/session/<id>`
and sends `PATCH /api/session/<id>` with `{"title": "<derived title>"}` only if the
session still has an empty title or one of the old generic placeholders. A title set by
opencode or the user is never overwritten, and the bridge patches once per session. The
first prompt can be a `say` or a decision answer; both write the first user line from the
session history. `POST /api/session` with a non-empty `title` still passes it through
directly and the bridge keeps it instead of replacing it with the first message.

**`prompt` starts the turn but returns no answer.** The call stores the sentence and starts
the agent; what comes back is the user message. The answer is read from the history: an
assistant message carries `content[]`, and the answer is the part with `type: "text"`, field
`text`. Reasoning parts carry a `text` field too, so the type filter is required.

**`generate` is the wrong tool.** It blocks, writes nothing into the history, and returns
`data.text` as an empty string whenever the model calls a tool (measured: 200,
`tokens.output` filled, `text: ""`). Use `prompt` and wait.

**Knowing when a turn is over.** `POST /api/experimental/session/<id>/wait` blocks until the
agent goes idle: 0.44 s on an idle session, 1.13 s for a short turn, 8.50 s on a turn with a
`sleep 5` tool call. The fallback is the `idle` message in the history with its `outcome`,
and `time.idle` on the session. One turn holds several assistant messages and exactly one
`idle` message; `finish: "stop"` is per step, not per turn. The bridge runs this call in a
background thread and retries it when its 120 s subprocess timeout expires, so a multi-minute
turn is never reported as a 504.

**History grows while a turn runs.** Polling
`GET /api/session/<id>/message?order=asc&limit=50` during a running turn already returns
the assistant message with a growing `content[type=text].text` while `time.completed` is
still null. The bridge polls this for the live preview and filters to `type: "text"`.
`GET /api/event` also exposes `session.text.started`, `session.text.delta` and
`session.text.ended`, but the bridge does not use SSE.

**`time.busy` is not a flag.** It is an epoch-ms timestamp for the start of the last run and
is never cleared: 11 of 12 measured sessions were idle while `busy` was still set.

**Assistant messages have a different schema than user messages.** User: `id, text, time,
type`. Assistant: `id, agent, content, cost, finish, model, rawFinish, time, tokens, type`.

**Messages do not hang on `time.updated` of the session.** A session can have `time.busy`
set and still deliver no answer if the run was not triggered.

**`opencode run` is not a path for speech.** Measured: 43.7 seconds total with 3.3 seconds
of model time. The rest is process start, plugins, MCP servers, session management.

**The model list depends on the location.** `GET /api/model` without a query answers for
the server's own working directory (`/home/pi` on the Pi) and can return an empty list.
Pass `location%5Bdirectory%5D=/home/pi/code` to get the catalog for the sessions'
project. `types=chat` is the default and
returns only chat models; variants are `{"id","settings"}` objects in opencode and their
ids are what a session model reference uses as `variant`. The catalog has 407 chat models
for `/home/pi/code` on 2026-12-21 (405 `active`, 2 `beta`, all `enabled`), so tests use a
fixture rather than a fixed count.

**There is no `GET /api/session/<id>/model`.** The current session model is the `model`
field of `GET /api/session/<id>`, already as `{"id","providerID","variant"}`. A session
created without a selection can report `model: null`; the effective default comes from
`GET /api/model/default?location[directory]=<dir>` (a `Model.Info`, take `id`, `providerID`
and `experimental.defaultVariant`). `POST /api/session/<id>/model` returns 204 with no
body. Omitting `variant` makes opencode store `"default"`, even when the model has a
`defaultVariant`. Missing `providerID` returns 400 `InvalidRequestError`, but opencode
accepts an unknown model id or variant id and stores it, so the bridge validates the
request against its cached chat model list first.

**Lavish review URLs live in message text.** The bridge extracts `http(s)` URLs on port
4387 with path `/session/<key>` (key letters, digits and hyphens) from user and assistant
messages and from turn answers, ignoring Markdown backticks, asterisks, underscores and
trailing punctuation around a URL.
Message history entries with one carry a `page` field next to `role`, `text`, `time`;
turn responses carry it on `user` and on the answer when present. Messages without a
Lavish URL keep their old shape. Extraction uses every message returned by a history
fetch, including `/history/hash`, `/history?after=<hash>` and older pages via
`/history?before=<cursor>`; a cold `GET /sessions` scans the latest window once per
session `updated` and caches the whole visible window so a later larger `history` limit
needs no second call.
The bridge also accepts direct page registrations at
`POST /sessions/<id>/page` with `{"url", "title"}` and stores them under
`STATE/pages/<id>.json` as `url`, `title`, `updated` entries (`updated` in epoch
milliseconds, matching opencode message times); `GET /sessions` exposes
`page` (latest URL or `null`) and `pages` (all entries, newest last). Deleting a session
drops its page file; a history fetch, a `say` prompt or its turn monitor that was still
in flight at that moment discards what it would have remembered. See `architecture.md`.

## Latest activity in assistant content

A tool part of an assistant message carries:

- `name` (for example `shell`, `execute`, `read`, `edit`)
- `state.status` (`streaming`, `running`, `completed`, `error`)
- `state.input` (for example `{"command": "..."}` for `shell`, `{"code": "..."}`
  for `execute`, `{"path": "..."}` for `read`/`edit`)
- `state.content` or `state.error` on done/error states; tool output and errors never
  go into the bridge activity.

The bridge extracts the latest valid tool part of a turn into `activity`:

```json
{"tool": "shell", "label": "Shell", "status": "running", "input": "sleep 5"}
```

`label` is a readable name for all tools (`Shell`, `Execute`, `Read`, `Edit`, `Search`,
`Fetch`, `List`, `Task`, `Skill`, `Todo`, or a title-cased fallback). `input` is a short
summary from the tool input (`command`, `code`, `path`, `query`, falling back to the
first non-output string field), truncated to at most 3 lines and 80 characters per line. Reasoning
parts, tool content and errors are ignored.

While a turn runs, `GET /sessions/<id>/turn` (and `POST .../say` when it returns 202)
carries the latest `activity` next to `partial` whenever one exists. The turn monitor
refreshes it from the same history poll as `partial`; done and failed turns drop it.
`GET /sessions/<id>/history` (and the `messages` of `GET /sessions?history=K` and older
history pages) attaches the last `activity` of a completed assistant turn to that
message; messages without tool activity keep their old shape.

## A call from Python

```python
subprocess.run(["opencode", "api", "GET", "/api/session"], capture_output=True, text=True)
```

On errors, the first line of the output is `HTTP 404 Not Found`, followed by the body.
