# Interface of the opencode service

The service runs on `127.0.0.1:49374`. It requires a login: a `curl` to `/api/...` gets 401.
The command `opencode api` brings the login along and is the way the bridge uses.

## Calls that carry

| Call | Effect | Measured |
|---|---|---|
| `GET /api/session` | all sessions with title, agent, time | 0.47 s |
| `POST /api/session` | create a session, `{"title","agent"}` | 0.5 s |
| `GET /api/session/<id>` | one session with state (`time.busy`) | 0.4 s |
| `GET /api/session/<id>/message` | history of the session | 0.4 s |
| `POST /api/session/<id>/prompt` | put a sentence into the session, `{"text"}` | 0.45 s |
| `POST /api/session/<id>/generate` | produce an answer, `{"prompt"}`, blocks | 71 s (!) |
| `POST /api/session/<id>/interrupt` | cancel a running answer | not checked |
| `DELETE /api/session/<id>` | delete the session | under 1 s |
| `GET /openapi.json` | the service's own interface description | 152 paths |

The full description is available at any time with `opencode api GET /openapi.json` and is
the truth, not this file.

## Pitfalls

**`prompt` alone produces no answer.** The call stores the sentence as a message
(`"delivery": "steer"`) and answers immediately. The answer only arises through `generate`
or through a running agent. Whoever sends only `prompt` waits forever for text.

**`generate` blocks.** A call with a question to the knowledge base ran 71 seconds and
delivered `data.text` as an empty string, although `tokens.output` was filled. The answer
text seems to lie in the field `content` for assistant messages, not in `text`. That is open
and must be clarified before the app can show the history.

**Assistant messages have a different schema than user messages.** User: `id, text, time,
type`. Assistant: `id, agent, content, cost, finish, model, rawFinish, time, tokens, type`.

**Messages do not hang on `time.updated` of the session.** A session can have `time.busy`
set and still deliver no answer if the run was not triggered.

**`opencode run` is not a path for speech.** Measured: 43.7 seconds total with 3.3 seconds
of model time. The rest is process start, plugins, MCP servers, session management.

## A call from Python

```python
subprocess.run(["opencode", "api", "GET", "/api/session"], capture_output=True, text=True)
```

On errors, the first line of the output is `HTTP 404 Not Found`, followed by the body.
