# Research: what happens to a second prompt while a turn is running (#193)

Ticket: #193. Branch: `research-second-prompt`. Checked on 2026-12-23 against
`main` at `4f46217`, the running opencode server through `opencode api`
(`GET /openapi.json` the same day), `bridge.py`, and the shared Kotlin client.

Sources are the OpenAPI description of the service, three probe sessions on the
running server, and the code in `bridge.py` and `shared/`. The probe sessions
lived in `/tmp/opencode`, were created for this check and deleted afterwards.

## Short answer

A second prompt meets three different guards depending on where it comes from.

| Where the prompt arrives | Result |
|---|---|
| App, while its own `ChatState` is `waiting` | Not sent. `ChatState.send` returns `false`; the send button stays disabled. |
| Bridge `POST /sessions/<id>/say` or a decision answer, while a bridge turn is pending | `409 {"accepted": false, "error": "a turn is already running in this session"}`. Nothing reaches opencode. |
| opencode `POST /api/session/<id>/prompt` directly | `200` with the stored inbox item. opencode never returns 409 for a running turn. The message enters the session inbox with `delivery: "steer"` (default) or `"queue"`. `steer` is delivered before the agent's next model call, even mid-work, and can replace the continuation of the first prompt. `queue` waits until the current work finishes, then is delivered in the same run. |

In both opencode modes there is one `idle` message at the end and one run.
`POST /api/experimental/session/<id>/wait` blocks through the second prompt and
returns only when the whole run, including the delivered second prompt, is done.
History order is delivery order, not submission order: a `steer` prompt sent
after a `queue` prompt overtakes it.

Because the bridge refuses the second prompt while it knows a turn is pending,
these opencode inbox mechanics are only reached when something talks to opencode
directly (another client, or a turn the bridge does not know about).

## What the OpenAPI description says

`GET /openapi.json`, checked 2026-12-23. The service on `127.0.0.1:49374`
describes the fields this way:

- `POST /api/session/{sessionID}/prompt`, request body has `text`, `delivery`,
  `resume`, `id`, attachments, `metadata`. Responses include `200` with
  `Session.Inbox.User`, and `409 ConflictError` for a reused message id, not for
  a running turn.
- `Session.Inbox.Delivery`: `steer` delivers before the agent's next model call,
  even mid-work. `queue` waits until the agent finishes its current work, then
  delivers one queued item at a time. Sending defaults to `steer`.
- `resume`: `false` adds the message to the inbox without starting the agent;
  it is delivered the next time the session runs.
- `GET /api/session/{sessionID}/inbox` lists undelivered items;
  `DELETE` cancels one; `PATCH` updates one.
- `POST /api/session/{sessionID}/interrupt?resume=true`: pending steer items are
  resumed, "while queued messages keep waiting".
- `POST /api/experimental/session/{sessionID}/wait`: "Wait until the session's
  agent stops running in this server process. Returns at once when idle."
  Documented response is `204` with no body.

## Probe A: second prompt with the default delivery (`steer`)

Session `ses_d5cd918acffe64wZ3WYNGXVRb3`, created and deleted for the probe.
All calls ran from `/tmp/opencode`:

```bash
opencode api POST /api/session -d '{"title":"research-second-prompt steer","agent":"general","location":{"directory":"/tmp/opencode"}}'
opencode api POST /api/session/ses_d5cd918acffe64wZ3WYNGXVRb3/prompt \
  -d '{"text":"Run the bash tool with command: sleep 4. Then reply with exactly: first answer."}'
# 0.3 s later, while that turn ran
opencode api POST /api/session/ses_d5cd918acffe64wZ3WYNGXVRb3/prompt \
  -d '{"text":"Reply with exactly: second answer."}'
opencode api GET  /api/session/ses_d5cd918acffe64wZ3WYNGXVRb3/inbox
opencode api POST /api/experimental/session/ses_d5cd918acffe64wZ3WYNGXVRb3/wait
opencode api GET  '/api/session/ses_d5cd918acffe64wZ3WYNGXVRb3/message?order=asc&limit=50'
```

The first prompt took 2.79 s to return (fresh session). The second prompt
returned HTTP 2xx (exit 0, about 1.3 s including process start), not 409:

```json
{"data":{"id":"msg_2a326f839001NRgwsy248LIVFc",
 "sessionID":"ses_d5cd918acffe64wZ3WYNGXVRb3",
 "time":{"created":1798033569868},"type":"user",
 "payload":{"text":"Reply with exactly: second answer."},"delivery":"steer"}}
```

Directly after, `GET .../inbox` showed that item still waiting:

```json
{"data":[{"id":"msg_2a326f839001NRgwsy248LIVFc",
 "time":{"created":1798033569868},"type":"user",
 "payload":{"text":"Reply with exactly: second answer."},"delivery":"steer"}]}
```

History after the wait (5 entries, one idle):

| # | type | content | time.created |
|---|---|---|---|
| 1 | user | Run the bash tool with command: sleep 4. Then reply with exactly: first answer. | 1798033568681 |
| 2 | assistant | reasoning + tool `shell: sleep 4` (completed 1798033580122), `finish: "tool-calls"` | 1798033573631 |
| 3 | user | Reply with exactly: second answer. | 1798033580200 |
| 4 | assistant | text `second answer`, `finish: "stop"` | 1798033580289 |
| 5 | idle | `outcome: "succeeded"` | 1798033585628 |

No assistant text `first answer` exists. The steer item was delivered after the
tool finished and before the next model call. The model answered the second
prompt and the run ended; the continuation of the first prompt was not produced.

The inbox item's `time.created` (1798033569868) is the arrival time. The user
message in history carries the same id with `time.created` 1798033580200, the
delivery time. `GET .../inbox` was empty after the wait.

`wait` returned HTTP 2xx with empty stdout and stderr, after 13.05 s, at the
idle entry. It did not return between the first tool step and the second answer.

## Probe B: second prompt with `delivery: "queue"`

Session `ses_d5cd84dc8ffei14cU5mFZ5qcto`, same first prompt, then:

```bash
opencode api POST /api/session/ses_d5cd84dc8ffei14cU5mFZ5qcto/prompt \
  -d '{"text":"Reply with exactly: second answer.","delivery":"queue"}'
```

Second prompt response, HTTP 2xx:

```json
{"data":{"id":"msg_2a327b81e0011qQ8DXZQc8iupg",
 "time":{"created":1798033618986},"type":"user",
 "payload":{"text":"Reply with exactly: second answer."},"delivery":"queue"}}
```

`GET .../inbox` held the item. History after `wait` (6 entries, one idle):

| # | type | content | time.created |
|---|---|---|---|
| 1 | user | Run the bash tool with command: sleep 4. Then reply with exactly: first answer. | 1798033618117 |
| 2 | assistant | reasoning + tool `shell: sleep 4` | 1798033621290 |
| 3 | assistant | text `first answer`, `finish: "stop"` | 1798033629021 |
| 4 | user | Reply with exactly: second answer. | 1798033630888 |
| 5 | assistant | reasoning + text `second answer.`, `finish: "stop"` | 1798033630968 |
| 6 | idle | `outcome: "succeeded"` | 1798033634184 |

Both answers exist, separated by the delivered user message. The queued item was
delivered after the first answer completed and answered inside the same run.
`wait` blocked 14.65 s, returned 2xx with an empty body, and only then was the
inbox empty. There was no idle entry between the two answers.

## Probe C: queued prompt, then a steer prompt

Session `ses_d5cd77a27ffeLFcBfEAuCUM3Lf`, same first prompt. 0.2 s after the
first, a `queue` prompt was sent; 0.6 s later a default (`steer`) prompt:

```bash
opencode api POST /api/session/ses_d5cd77a27ffeLFcBfEAuCUM3Lf/prompt \
  -d '{"text":"Reply with exactly: queued answer.","delivery":"queue"}'
opencode api POST /api/session/ses_d5cd77a27ffeLFcBfEAuCUM3Lf/prompt \
  -d '{"text":"Reply with exactly: steer answer."}'
```

The inbox at that moment listed both in submission order: queued
`msg_2a3288aed001bjY0KrHPgVZVuR`, then steer `msg_2a3288d300016sgHIh703c8xxw`.
History after `wait` (7 entries, one idle) shows the opposite delivery order:

| # | type | content | time.created |
|---|---|---|---|
| 1 | user | first prompt | 1798033672270 |
| 2 | assistant | tool `shell: sleep 4` | 1798033675018 |
| 3 | user | Reply with exactly: steer answer. | 1798033683399 |
| 4 | assistant | text `steer answer.` | 1798033683464 |
| 5 | user | Reply with exactly: queued answer. | 1798033686595 |
| 6 | assistant | text `queued answer.` | 1798033686695 |
| 7 | idle | `outcome: "succeeded"` | 1798033689161 |

The steer prompt overtook the earlier queued prompt and was delivered before the
next model call. The queued prompt was delivered after that work finished. The
first prompt's `first answer` was again missing. `wait` blocked 15.08 s and
returned 2xx with an empty body.

## The bridge: turn lock, turn file, turn monitor

The bridge never sends a second prompt into a running turn it started. Two
guards sit in `say` (`bridge.py:2840-2900`):

- `_session_lock(sid, "turn")` is an in-process `RLock` per session
  (`bridge.py:2330-2339`). `say` takes it with `acquire(blocking=False)`; if it
  fails the answer is `409 {"accepted": false, "error": "a turn is already
  running in this session"}` (`bridge.py:2844-2849`). The lock is held across
  the opencode prompt call, the turn file write, the monitor start and
  `done.wait(TURN_GRACE)` (1.0 s, `bridge.py:78,2895`), and released in the
  `finally` at `bridge.py:2900`.
- After taking the lock, `say` reads `get_turn(sid)` and returns the same 409
  when the stored turn has `state == "pending"` (`bridge.py:2852-2857`). This
  covers the time after the HTTP handler released the lock: a pending turn stays
  pending for the whole run, which can be much longer than the 1 s grace. A turn
  in `done` or `failed` does not block a new prompt. For an accepted turn `say`
  answers 202 with `{"accepted": true, "pending": true, "turn": <id>, ...}`
  while it runs, 200 with the answer when it finished within the 1 s grace, and
  502 when the stored turn failed (`bridge.py:2631-2662`).
- Decision answers (`POST /sessions/<id>/decision`, `bridge.py:2968-2981`) use
  the same lock and the same pending check and return the same 409 message.

The turn file `STATE/turns/<sid>.json` (`_turn_path` at `bridge.py:2444`,
`get_turn`/`set_turn` under `_TURN_LOCK` at `bridge.py:2466-2476`) is written
after opencode accepted the prompt. It holds one turn: `id`, `state: "pending"`,
`created`, `user` (`text`, `time`, optional `page`) and `user_id`, the id of the
first prompt's user message (`bridge.py:2885-2892`). The turn file has no field
for a second prompt.

`_monitor_turn` (`bridge.py:2491-2568`) waits for the turn to end:

- A daemon poller every `PARTIAL_POLL = 0.5 s` (`bridge.py:80`) reads the
  history and calls `turn_answer(raw, user_time, user_id)` and `turn_activity`
  (`bridge.py:2501-2519`). It only updates while the stored turn is still
  `pending` and has the same turn id.
- The main loop calls `wait_for_turn(sid)`, which is
  `POST /api/experimental/session/<sid>/wait` with `WAIT_TIMEOUT = 120` s
  (`bridge.py:49,788-789,2528`). A 504 is retried after `WAIT_RETRY = 1.0 s`
  (`bridge.py:79,2531-2533`). A 2xx leads to one history read and one update to
  `done` or `failed` (`bridge.py:2539-2557`).
- `turn_answer` (`bridge.py:917-937`) picks every message from the first entry
  whose id equals `user_id` (`_anchored_messages`, `bridge.py:897-914`) and
  joins the text parts of all assistant messages with no separator. It fails the
  turn when an `idle` entry after that point has an outcome other than
  `succeeded`.

Interaction with a second prompt that reaches opencode directly, for example
from another client while the bridge turn is pending:

- `wait` keeps blocking through the steered or queued second prompt and there is
  one idle entry. The monitor therefore stays in waiting state for the whole
  combined run and marks the one bridge turn `done` only at the end.
- For `delivery: "queue"` the history from the first prompt's `user_id` holds
  both assistant answers, so `turn_answer` would return them concatenated with
  no separator (the probe texts would give `first answersecond answer.`). The
  partial poll would show the growing concatenation too.
- For the default `steer` delivery the first prompt's continuation can be
  missing; the answer computed from the first `user_id` is whatever assistant
  text followed, in probe A `second answer`. The bridge would report that as
  the answer to the first prompt. The turn file still describes only the first
  prompt's `user`.
- `GET /sessions/<id>/turn` starts the monitor again for a stored pending turn
  (`bridge.py:2725-2737`); `start_turn_monitor` deduplicates by `(sid, turn_id)`
  through `_ACTIVE_TURNS` (`bridge.py:2571-2588`) and anchors the restarted
  monitor on the same first `user_id`. The history read in the monitor uses
  `session_history(sid)` with the default limit 50 (`bridge.py:2540,670-677`);
  a combined run with more than 50 raw entries could push the first `user_id`
  out of that window.

One gap in that guard: `say` does not ask opencode whether a run is active. If
opencode is already running a turn that the bridge has no pending turn file for
(started by another client, or with no turn file on disk), the bridge lock and
the pending check both pass, and the bridge sends its prompt with no `delivery`
field. opencode then treats it as a default `steer` into the running turn. The
bridge writes a new turn file anchored at its own `user_id`, while the earlier
client's turn is still running in the same opencode run. This is read from the
code; it was not triggered in the probes.

## What the app does

- `ChatState.send` returns `false` before any HTTP call when `waiting` is true,
  `messages` is null or the text is blank
  (`shared/src/commonMain/kotlin/de/hohlbein/agenteverywhere/shared/ChatState.kt:253-254`).
  `waiting` is set for the duration of the `send` call (`ChatState.kt:255,306`).
- `loading` is `messages == null || waiting || reloading` (`ChatState.kt:68`),
  and `PhoneChatUi.canSend = !state.loading && input.isNotBlank()`
  (`shared/src/commonMain/kotlin/de/hohlbein/agenteverywhere/shared/PhoneChat.kt:41`).
  The send button uses `enabled = ui.canSend`
  (`shared/src/jvmCommonMain/kotlin/de/hohlbein/agenteverywhere/shared/ui/AeChatScreen.kt:432`),
  and the inline form-button path checks `!state.waiting` explicitly
  (`AeChatScreen.kt:243`). So in one chat screen a second prompt cannot be
  submitted while that `ChatState` is sending.
- A turn running elsewhere (another channel or device) sets `pendingElsewhere`
  (`ChatState.kt:61,196`), not `waiting`; it is shown through `activityState`
  (`ChatState.kt:64`) and the 1 s poll (`AeChatScreen.kt:164-168`). It does not
  disable `canSend`. Sending then reaches the bridge, gets the 409, and
  `HttpBridgeClient` turns the JSON `error` field into
  `BridgeResponseException(409, "a turn is already running in this session")`
  (`HttpBridgeClient.kt:527-544`). `ChatState.send` catches that, keeps the
  pending turn's activity visible via `pendingTurnOrNull()` and sets `error`
  (`ChatState.kt:298-303`). The draft is restored through `restoreFailedSend`.

## Not checked

- `PATCH /api/session/<id>/inbox/<inboxID>` (changing a pending item's delivery
  or payload) and cancelling a queued item with `DELETE` were not exercised.
- `resume: false` as a second prompt while a turn runs was not exercised. The
  OpenAPI text says it stays in the inbox until the session runs next.
- Only one model and agent (`deepseek-v4.1-flash`, `general`) was used. Whether
  a model follows the older instruction after a steer message depends on the
  model; the probes show that it can answer only the newer message and leave
  the earlier request without its expected text.
- The exact numeric HTTP status of `wait` on success is not printed by
  `opencode api`. The calls exited 0 with empty stdout and stderr, and
  `bridge.py` treats 200 and 204 as success. The existing note in
  `docs/opencode-answers.md` records HTTP 200 with an empty body while the spec
  lists 204.
