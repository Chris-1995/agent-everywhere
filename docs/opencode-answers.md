# Where the answer text lives

Measured on 08.12.2026 against the running service on `127.0.0.1:49374`. Every call went
through `opencode api`, the way the bridge does. For the probe I created one session, sent
four turns into it and deleted it again.

Answer in one line: the answer is `data[].content[].text` where the content part has
`type: "text"`. Not `text`, not `data.text`.

## The field path

```
GET /api/session/<id>/message
  .data[]                     messages, newest first unless order=asc
  .type == "assistant"
  .content[]                   parts, in order: reasoning, tool, text
  .type == "text"
  .text                        the answer sentence
```

An assistant message has no top-level `text`. Its keys are `id, time, type, agent, model,
content, finish, rawFinish, cost, tokens`. `content` holds parts of three types:
`reasoning`, `text`, `tool`.

Reasoning parts carry a `text` field too. A client that reads `content[].text` without
checking `type` reads the model's thinking instead of the answer. Take every part with
`type == "text"`, join them in order, ignore the rest. A finished turn usually has exactly
one text part at the end; a turn with tool calls has tool parts before it.

Trimmed payload of a real assistant message (`GET /api/session/ses_da932c78.../message?type=assistant&limit=1`):

```json
{
  "id": "msg_256f35330001unw7mNwOnX6p8V",
  "type": "assistant",
  "agent": "general",
  "finish": "stop",
  "time": {
    "created": 1796755116879,
    "firstToken": 1796755118848,
    "streamed": 1796755126728,
    "completed": 1796755126736
  },
  "tokens": { "input": 1676, "output": 397, "reasoning": 250,
              "cache": { "read": 157184, "write": 0 } },
  "content": [
    { "type": "reasoning",
      "text": "Right: location filter rejects London/Dublin/Netherlands…" },
    { "type": "text",
      "text": "SpaceX hat in Deutschland sieben Stellen offen. Eine passt.\n\n| Stelle | Score | …" }
  ]
}
```

`content[1].text` is the answer. `content[0].text` is reasoning and must not be shown.

The shortest complete example, from the probe turn "Run the bash tool: sleep 5. Then reply exactly: slept.":

```json
{
  "id": "msg_257187d31001t5V7rM83fEQS31",
  "type": "assistant",
  "finish": "stop",
  "time": { "created": 1796757552471, "firstToken": 1796757553425,
            "streamed": 1796757553440, "completed": 1796757553446 },
  "tokens": { "input": 169, "output": 5, "reasoning": 0,
              "cache": { "read": 12928, "write": 0 } },
  "content": [ { "type": "text", "text": "slept" } ]
}
```

## Why the old note saw an empty `data.text`

`generate` is a side channel, not the conversation. The OpenAPI description says it
directly: *"Generate transient text from the current session context without mutating
session history."* Measured: after `generate` the message count and every timestamp of the
session stayed the same.

It also returns an empty string when the model spends its output on a tool call:

```
POST /api/session/<id>/generate  {"prompt":"Use the bash tool to list the files in docs/ …"}
HTTP 200, blocked 3.37 s
{"data":{"text":"","tokens":{"input":106,"output":66,"reasoning":187,
                             "cache":{"read":9728,"write":0}},"cost":0}}
```

So `tokens.output` counts 66 tokens, `data.text` is empty, and the status is 200. The note
on 29.11.2026 recorded the same shape after a knowledge-base question and read it as "the
answer must be elsewhere". It is elsewhere, but only because `generate` is not the turn.
A plain prompt into the same field works fine:

```
POST /api/session/<id>/generate  {"prompt":"Reply with exactly: generate probe ok"}
HTTP 200, blocked 1.75 s, {"data":{"text":"generate probe ok", …}}
```

`data.text` is empty whenever the model's reply has no text part, mostly when it calls a
tool or answers in reasoning only. `generate` is usable for a one-off string built from
the session context. It is not usable to run a turn.

## The trigger: `prompt`, not `generate`

`POST /api/session/<id>/prompt` with `{"text": "..."}` starts the agent. The `resume` field
defaults to true; `resume: false` only fills the inbox. Measured: a prompt on an idle
session produced `time.busy`, the session appeared in `GET /api/session/active`, and a new
user plus assistant plus idle message showed up in the history.

```
POST /api/session/<id>/prompt  {"text":"One short sentence: what is 2+2?"}
HTTP 200, 0.47 s
{"data":{"id":"msg_257170b85001IPeWcU45eLPpsx", … ,"type":"user",
         "payload":{"text":"One short sentence: what is 2+2?"},"delivery":"steer"}}
```

The call returns the stored user message with its id. That id is the anchor for reading the
answer: take assistant messages whose `time.created` is greater than it. The call returns
once the message is queued, not when the answer exists.

The old pitfall "prompt alone produces no answer" is wrong as written. `prompt` does start
the agent; the response just contains no answer, because the answer is written later into
the history. `delivery: "steer"` only says how the message reaches a running agent, not
that anything is missing.

Use `prompt` and read the history. Use `generate` only if the answer should leave no trace.

## How a client knows a turn is finished

The turn is over when an `idle` message exists with `time.created` at or after the user
message. One turn produces several assistant messages (one per model step) and exactly one
`idle` message at the end. The SpaceX turn above had five assistant messages and one idle
message. So `finish: "stop"` and `time.completed` on an assistant message are per step,
not per turn.

Four ways to wait, from most direct to most indirect:

| Way | What it gives | Measured |
|---|---|---|
| `POST /api/experimental/session/<id>/wait` | returns when the agent stops; returns at once when idle | 0.44 s idle, 1.13 s short turn, 8.50 s on a turn with `sleep 5` |
| `GET /api/session/<id>` | `time.idle >= time.busy` and `outcome` set | 0.40 s |
| `GET /api/session/<id>/message?type=idle&limit=1` | the idle message with `outcome` and `time.created` | 0.44 s |
| `GET /api/session/active` | session absent from the map means idle | 0.70 s |
| `GET /api/event?types=session.execution.*` | SSE push, `started/succeeded/failed/interrupted` | not tested, volatile per spec |

`wait` is the right call for the bridge: one request, no polling, no timestamp arithmetic.
It answered `HTTP 200` with an empty body in every case; the spec says 204. It also blocks
until the agent has really stopped, even when called immediately after `prompt` (measured
8.50 s on the `sleep 5` turn, so it cannot have returned on a half-started agent).

The idle message and the session agree:

```json
{"id":"msg_257188138001RzF8TRlci3KWK9","time":{"created":1796757553464},
 "type":"idle","outcome":"succeeded"}
```

The session at the same moment had `time.idle: 1796757553464` and `outcome: "succeeded"`.

`outcome` is one of `succeeded`, `failed`, `interrupted`. On failure the idle message
carries an `error` object with `type`, `message` and optional `status`/`response`.

## What `time.busy` says and does not say

`time.busy` is a timestamp in epoch milliseconds, not a flag. It marks the start of the last
run. It stays set after the run has finished and is never cleared. A session that never ran
has no `busy` at all.

That makes "busy is set" useless as a running check. Measured over 12 sessions: 11 had
`busy < idle` and were not in `GET /api/session/active`; the one running session (a live
agent) had `busy > idle` and no `idle` at the end. After a finished turn, `busy` is still
there.

| Session | `busy` | `idle` | running |
|---|---|---|---|
| finished | 1796755075778 | 1796755126794 | no |
| finished | 1796757481664 | 1796757482754 | no |
| live | 1796757395449 | absent | yes |

What it does tell you: when the current or last run started, and with `idle` whether that
run is over (`idle > busy`). What it does not tell you: whether an agent is running right
now, or whether a run was ever triggered for a particular message. `time.updated` moves
when a message is stored, so it is not a completion signal either. Use `wait`,
`GET /api/session/<id>`'s `idle`/`outcome`, or `GET /api/session/active`.

## Measured timings

All through `opencode api`, wall clock including process start.

| Call | Time |
|---|---|
| `GET /api/session` (50 sessions) | 0.47–0.57 s |
| `POST /api/session` | 0.48 s |
| `POST /api/session/<id>/prompt` warm | 0.47–0.50 s |
| `POST /api/session/<id>/prompt` first on a fresh session | 2.31 s |
| `POST /api/experimental/session/<id>/wait` idle | 0.44 s |
| `POST /api/experimental/session/<id>/wait` short turn | 1.13 s |
| `GET /api/session/<id>/message` | 0.44–0.56 s |
| `GET /api/session/<id>` | 0.40 s |
| `GET /api/session/active` | 0.70 s |
| `POST /api/session/<id>/generate` plain text | 1.48–1.75 s |
| `POST /api/session/<id>/generate` tool prompt, empty text | 3.37 s |
| `DELETE /api/session/<id>` | 0.47 s |

End to end for a short turn, prompt to answer text in hand: 2.48 s (0.47 prompt, 1.13 wait,
0.44 read, rest overhead). The same path with a `sleep 5` tool call: 9.86 s.

The 71 s in `opencode-api.md` was a knowledge-base question on `generate`, not a normal
turn. The agent's own knowledge search is what takes that long, not the trigger.

## The status line is on stderr

A client that reads only stdout misses the status. Measured on a deleted session:

```
stdout: {"_tag":"SessionNotFoundError","sessionID":"…","message":"Session not found: …"}
stderr: HTTP 404 Not Found
exit:   1
```

`bridge.py`'s `_api` reads stdout and looks for a leading `HTTP ` there. It therefore
reports status 200 and a string body for a 404. Reading `stderr` and the return code, or
checking for `_tag` in the parsed body, catches it. Not fixed here, see ticket.

## Recipe for the bridge

```python
user = api("POST", f"/api/session/{sid}/prompt", body={"text": sentence})["data"]
api("POST", f"/api/experimental/session/{sid}/wait")          # blocks until done
msgs = api("GET", f"/api/session/{sid}/message?order=asc&limit=50")["data"]
answer = "".join(
    part["text"]
    for m in msgs
    if m["type"] == "assistant" and m["time"]["created"] >= user["time"]["created"]
    for part in m["content"]
    if part["type"] == "text"
)
```

`order=asc` keeps the parts in the order the model wrote them. With `desc` (the default)
the turns come newest first and the concatenation would be reversed.

## Open

`wait` is marked experimental: *"may change without compatibility guarantees."* If that
matters for the app, fall back to polling `GET /api/session/<id>` for `time.idle` and read
the history. The idle message in the history is the stable signal; `wait` is only a
convenience on top of it.
