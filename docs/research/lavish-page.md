# Research: how does a session's Lavish page URL get to the bridge?

Ticket: #117. Branch: `research-lavish-page`. Checked on 2026-12-21 against the running
bridge, the Lavish state and the repository.

## Answer in one paragraph

Lavish already stores the correct review URL for every Lavish session, but it does not
know the opencode session id: `/mnt/oc-storage/lavish/state/state.json` has per Lavish
session `key`, `file`, `url`, `status` and `updated_at`. The bridge never emits a `page`
field today, although the app already parses `Session.page` and has a fullscreen WebView
`PageOverlay`. The clean path is explicit registration from the side that knows both ids:
a bridge endpoint `POST /sessions/<id>/page` (or `PUT`) stores the Lavish URL for that
opencode session, and `GET /sessions` includes it. The agent shell has
`OPENCODE_SESSION_ID`; the `lavish-axi` wrapper could call the bridge automatically, or
the agent can call it after starting the page.

## What exists today

### Lavish state

`/mnt/oc-storage/lavish/state/state.json` has a top-level `sessions` object keyed by
`sessionKey(absolute_file_path)` (a hash of the canonical artifact path). Each entry has:

- `key` (e.g. `4a5c31faf8d7a35b`),
- `file` (absolute path under `/mnt/oc-storage/lavish/artefakte/...`),
- `url` (`http://opencode-server.tail310833.ts.net:4387/session/<key>`),
- `status`, `pending_prompts`, `prompts`, `chat`, `updated_at` and UI bookkeeping.

Measured: 40 sessions in `state.json`; the two feature-hub pages of this opencode session
are `4a5c31faf8d7a35b` and `76f8f80bd793ed9a`. There is no opencode session id and no
metadata field for one. `lavish-axi` keys its state by artifact file path, not by the
calling opencode session.

### Bridge

- Runs as `agent-everywhere.service` on `127.0.0.1:8787` (`deploy/agent-everywhere.service`);
  reachable from the Pi itself.
- State dir defaults to `~/.local/share/agent-everywhere` with `meta/`, `cards/`, `turns/`.
- `GET /sessions` returns `id`, `title`, `agent`, `kind`, `updated`, `channel` (plus
  previews when `history` is asked). It has no `page` field.
- Existing per-session POST patterns: `POST /sessions/<id>/channel`,
  `POST /sessions/<id>/card`, `POST /sessions/<id>/decision`; delete removes
  `_meta_path`, `_card_path`, `_turn_path`.

### App

- `Session` has `page: String?` (`shared/.../Models.kt`); `HttpBridgeClient` parses the
  session JSON field `page` as an optional string.
- `PageOverlayState` (`shared/.../PhoneChat.kt`) drives the fullscreen Compose `Dialog`
  with `WebView` in `app/.../PhoneChatScreen.kt`; URL strings load with `loadUrl`, other
  strings as HTML.
- `AeChatScreen` shows an `Open page` row when `page` is non-blank. The bridge does not
  emit `page`, so in practice the overlay is never reached.

### Agent shell

`OPENCODE_SESSION_ID` is set in the shell (`ses_...`), and the current `lavish-axi` wrapper
`/usr/local/bin/lavish-axi` is a shell script that exports the state dir and `exec`s
`/usr/bin/lavish-axi`, so it inherits the environment.

## Options compared

| Option | How it works | Reliability |
|---|---|---|
| Explicit registration | Agent or `lavish-axi` wrapper calls `POST /sessions/<id>/page` with the Lavish URL; bridge stores it per session. | High; both ids are known at registration time. Needs a caller. |
| Parse session messages | Bridge scans chat history for `:4387/session/<key>` URLs. | Fragile: depends on the agent posting the link; misses pages never mentioned; ambiguous when several pages exist. |
| Scan Lavish state | Bridge reads `state.json` and matches by file path or timestamp. | No opencode id in Lavish state; matching is guesswork. |

## Proposed bridge contract

- `POST /sessions/<id>/page` with `{"url": "http://opencode-server.tail310833.ts.net:4387/session/<key>", "title": "<optional>"}`
  (or a `pages` list). Validate that the URL is an `http(s)` Lavish review URL; store under
  `STATE/pages/<sid>.json` (list of pages with `url`, `title`, `updated`), latest last.
- `GET /sessions` includes `page` = latest page URL (matches the existing `Session.page`
  field) and optionally `pages` = the full list for the multiple-pages question (#119).
- `GET /sessions/<id>/page` (optional) for one session; `DELETE /sessions/<id>` removes the
  page file like `meta`, `cards`, `turns`.
- Registration source: the `lavish-axi` wrapper can register automatically when
  `OPENCODE_SESSION_ID` is set and the bridge is reachable (read the URL from state.json
  by artifact file path or parse the printed URL); otherwise the agent calls the endpoint.
  The mechanism is decided in #118.

## Sources

- `/mnt/oc-storage/lavish/state/state.json` (40 sessions, fields above).
- `/usr/local/bin/lavish-axi` wrapper and `/usr/bin/lavish-axi` (`sessionKey`, state
  reading).
- `deploy/agent-everywhere.service`, `bridge.py` on `origin/main` (routes, state paths).
- `shared/.../Models.kt`, `HttpBridgeClient.kt`, `PhoneChat.kt`,
  `app/.../PhoneChatScreen.kt`, `shared/.../AeChatScreen.kt`.
- Shell environment: `OPENCODE_SESSION_ID=ses_d68720cbcffez52sJx039UZ2CT`.
