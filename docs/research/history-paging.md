# Research: paging backwards through opencode session history

Ticket: #115. Branch: `research-history-paging`. Measured on 2026-12-21 against the
running opencode service on the Pi with `opencode api GET`.

## Answer in one paragraph

The opencode service already supports opaque cursor pagination on
`GET /api/session/<id>/message`. Request the newest page with `order=desc&limit=N`, then
follow `cursor.next` with `limit=N&cursor=<opaque>` to walk backwards through older raw
messages. Do not combine `cursor` with `order`; the cursor carries the order and the
direction. `limit` defaults to 50 and is capped at 200. The bridge can build older visible
pages on top of this cursor, but it has to keep the raw-page boundary and the assistant
turn grouping consistent, and it must cap `limit` at 200.

## Service contract

Source: `opencode api GET /openapi.json`, path
`/api/session/{sessionID}/message`, operation `session.message.list`.

Query parameters:

| Parameter | Meaning |
|---|---|
| `limit` | Maximum messages per page. Omitted: default page size. Measured default: 50. Maximum: 200. |
| `order` | `asc` (oldest first) or `desc` (newest first). Used on the first page only. |
| `cursor` | Opaque cursor from `cursor.previous` or `cursor.next` of the previous response. Do not combine with `order`. |
| `type` | Filter by message type before pagination (`user`, `assistant`, `idle`, `synthetic`, `system`, ...). Pass the same filter when following a cursor. |

Response shape (`SessionMessagesResponse`):

```json
{
  "data": [/* Session.Message.Info */],
  "cursor": { "previous": "<opaque>|null", "next": "<opaque>|null" }
}
```

A decoded cursor is base64 JSON like
`{"id":"msg_...","order":"desc","direction":"next"}`.

## Measured behaviour

Session `ses_d6b5b1002ffezOXqqGObjMSlrz` (251 raw messages):

| Probe | Result |
|---|---|
| `order=desc&limit=5` | 5 newest raw messages, newest first; both `cursor.next` and `cursor.previous` present. |
| Follow `cursor.next` with `limit=5` | Next older page, still newest first. Repeating walks the whole history backwards. |
| `order=asc&limit=10`, follow `cursor.next` | Walks forward to newer messages. `cursor.previous` on the first page returns 0 messages. |
| `order=desc&limit=10`, follow `cursor.next` | 27 pages for 251 raw messages, 251 unique ids, strictly descending `time.created`, no gaps or duplicates. |
| Default `order=desc` (no `limit`) | 50 messages. |
| `limit=200` | 200 messages, accepted. |
| `limit=201` | HTTP 400 `InvalidRequestError`: `Expected a value less than or equal to 200 at ["limit"]`. |
| `limit=0` or `limit=-1` | HTTP 400 `InvalidRequestError`. |
| `cursor=not-a-cursor` | HTTP 400 `InvalidCursorError`: `Invalid cursor`. |
| `order=asc&cursor=<desc cursor>` | HTTP 400 `InvalidCursorError`: `Cursor cannot be combined with order`. |
| `type=user` | Only user messages, paginated with its own cursors. |

### Raw history versus visible chat turns

The raw stream includes assistant steps, idle, synthetic and system messages. The bridge's
`chat_turns()` groups consecutive assistant messages into one turn and drops assistant
steps without answer text.

For the same 251 raw messages: 6 `user`, 239 `assistant`, 3 `system`, 2 `idle`,
1 `synthetic`. `chat_turns()` yields 8 visible turns (6 user turns and 2 assistant
answers). Fetching by visible-message count therefore needs an overfetch and must not
assume one raw page equals one visible page.

Also measured: the bridge on `origin/main` sets `HISTORY_RAW_MAX = 1000` in
`recent_messages()`. A direct request with `limit=500` or `limit=1000` is rejected with
HTTP 400, so that constant is above the service maximum and can fail on a very long
session. Cap it at 200 or page with a cursor.

## Proposed bridge contract

Keep the existing tail path (`GET /sessions/<id>/history?limit=N&after=<hash>` and
`GET /sessions/<id>/history/hash`) for new messages. Add an older-page path:

```text
GET /sessions/<id>/history?limit=<visible>&before=<cursor>
```

Response:

```json
{
  "messages": [/* visible chat turns, oldest first */],
  "next": "<opencode cursor for the next older page>|null",
  "has_more": true
}
```

Bridge behaviour:

1. First older page (no `before`): call opencode with `order=desc&limit=min(max(limit*4, 20), 200)`
   and reverse the raw page to oldest-first before `chat_turns()`. Return the opencode
   `cursor.next` as `next`.
2. Following pages: call `limit=min(max(limit*4, 20), 200)&cursor=<before>`; do not pass
   `order`. Keep the cursor opaque to the app.
3. Assistant turns can cross a raw page boundary. If the oldest part of the page begins
   inside an assistant turn, fetch one more raw page and join before returning, or drop
   the incomplete leading assistant turn the way `recent_messages()` already does and
   keep the raw cursor aligned so the next page cannot skip a step.
4. Dedupe with the local cache: the existing `mergeChatMessages()` matches by
   `role|time` overlap. The opencode message id is stable and present on every raw
   message; returning it (or keeping an overlap message) makes older-page merging exact.
   Older pages never change the existing hash window; the cached older pages stay when
   new messages arrive.
5. Return `next = null` and `has_more = false` when opencode returns `cursor.next = null`.

## Sources

- `/api/session/{sessionID}/message` in `opencode api GET /openapi.json` (parameters,
  `SessionMessagesResponse`, cursor description).
- `bridge.py` on `origin/main`: `session_history()`, `recent_messages()`,
  `HISTORY_RAW_MAX`, `chat_turns()`, `mergeChatMessages()`.
- Measurements above with `opencode api GET` against
  `ses_d6b5b1002ffezOXqqGObjMSlrz` and the current session
  `ses_d68720cbcffez52sJx039UZ2CT`.
