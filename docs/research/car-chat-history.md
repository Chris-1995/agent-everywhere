# Research: how can the car show a chat history (#158)

Stand 2026-12-21. Sources: AndroidX Car App Library 1.7.0 sources, developer.android.com
templated-messaging / list-template / template-restriction guides, and the code in
`car/`, `shared/`, `app/`.

## What the car module does today

- The car chat only loads ten messages from the bridge, not 100: `ChatScreen` builds
  `ChatState(client, session.id, historyLimit = CHAT_TURNS)` and `CHAT_TURNS = 10`. The
  shared default is `CHAT_HISTORY_LIMIT = 100`. The car passes no `ChatCacheStore`, so
  cached history is neither read nor written there; the cache is only created for delete
  cleanup in `SessionsScreen`.
- `buildChatTemplate` adds status rows, one `ConversationItem` built from
  `recentMessages(messages).map(::carMessage)` (last ten, blank filtered), and an optional
  error row. The session list is a list of `ConversationItem`s, one per session, with
  previews of the last messages fetched as five preview messages (`SessionsScreen` calls
  `sessionsWithMessages(limit = 10, historyLimit = 5)`).
- `recentMessages` takes the last `CHAT_TURNS` (10); `carMessage` sends the raw Markdown
  text as `CarText.create(message.text)`, so Markdown symbols show as text in the car.
- Manifest already matches the templated-messaging prerequisites: category
  `androidx.car.app.category.MESSAGING`, `minCarApiLevel = 7`, `<uses name="notification"/>`
  and `<uses name="template"/>`. Notifications use `NotificationCompat.MessagingStyle`
  with reply and mark-as-read actions.

## ConversationItem in a ListTemplate: host rendering and contract

- `ConversationItem` (`@RequiresCarApi(7)`) is an `Item` accepted only in list-like
  containers: `RowListConstraints` permits `Row` or `ConversationItem` and leaves
  `ConversationItem` unchecked ("ExperimentalCarApi -- unrestricted for now"). Docs allow
  `ConversationItem` lists in `ListTemplate` or `SectionedItemTemplate`.
- It has **no click listener**: `ItemList.getOnClickDelegate` only knows `Row` and
  `GridItem`. Its only callbacks are `ConversationCallback.onMarkAsRead()` and
  `onTextReply(String)`. It allows at most **one** custom action (icon and one title) —
  the session list uses that slot for Delete.
- Contract: unique `id`, `title`, self `Person` with non-null name and key, messages sorted
  oldest to newest, non-null, non-empty, and a `ConversationCallback`. `CarMessage` has an
  optional sender (`Person`, name+key), a `CarText` body and/or multimedia URI, epoch
  millis time and a read flag; a self-sent message's sender may be null or self.
- Docs: each `ConversationItem` automatically displays actions for playing a message,
  marking it read and replying; users read and reply via Gemini/Google Assistant.
  Templated messaging is in beta and publishable only to internal/closed testing tracks,
  and templated messaging apps must also support notification messaging.
- How the host renders it is not in the library; it only serializes the model. A 2023
  third-party report (unverified, non-primary) describes selecting a `ConversationItem`
  as launching Assistant, which reads the message and asks whether to reply, not a
  scrollable bubble transcript. The exact current host UI (preview row versus expandable
  conversation detail, whether it scrolls the supplied messages) is **unverified**.
  Nothing in the API lets the app open its own screen from the item; the app's session
  list gets row selection only by making the `ItemList` selectable with
  `setOnSelectedListener`, which works because `ConversationItem` has no click listener.
- So `ConversationItem` is a messaging card, not a history surface: no click hook, no
  request-more, docs recommend the most recent messages only.

## Message/text limits, scrolling, realistic counts

- Library caps in `ListTemplate`: `MAX_ALLOWED_ITEMS = 100` and
  `MAX_MESSAGES_PER_CONVERSATION = 10`, explicitly to stay under Android's 1 MB binder
  transaction limit. `ListTemplate.Builder.build()` truncates: a normal item costs 1 slot,
  a `ConversationItem` costs 1 + one slot per message, messages are capped at 10 and
  excess messages are dropped from the oldest end (newest kept). Passing more than 10
  messages never helps.
- Host content limit is separate: a `ListTemplate` list should be at most
  `ConstraintManager.CONTENT_LIMIT_TYPE_LIST`; the host ignores items over that limit.
  The library resource minimum is `content_limit_list = 6`; hosts may allow more and apps
  must query `ConstraintManager.getContentLimit` at runtime. How the host counts a
  `ConversationItem` against that limit (1 item versus 1+messages) is unverified.
- Docs recommend at most 5-10 most recent or most important conversations with no more
  than 5 most recent messages each.
- No character limit on `ConversationItem`/`CarMessage`; `CarText` accepts only
  `CarSpan` spans and strips all others. A per-message character limit or whether the host
  scrolls a multi-message conversation view is not documented (unverified). Row secondary
  text is truncated to 2 lines while driving and shown longer while parked.

## Templates for longer read-only history, and paging back

| Template | Car API / status | Row / item limits | Text limits | Notes |
|---|---|---|---|---|
| `ListTemplate` (rows) | 1.0 | Item count ≤ host `CONTENT_LIMIT_TYPE_LIST` (default 6); library truncates at 100 | Up to 2 secondary texts per row, 1 line each, one alone wraps to 2 | Rows can carry one click listener or the list can be selectable, not both; refresh only counts as refresh when title and row count + row titles are unchanged |
| `LongMessageTemplate` | API 2 | Single message, no rows | One `CarText` message, several paragraphs; up to 2 actions with `ParkedOnlyOnClickListener` | Body **only while parked**; does not count against template quota |
| `PaneTemplate` | 1.0 | Rows ≤ host `CONTENT_LIMIT_TYPE_PANE` (resource default 4) | Rows up to 2 text lines, no row click listener; up to 2 Pane actions | Small capacity |
| `SectionedItemTemplate` | `@ExperimentalCarApi` in 1.7.0 (stable/API 8 in 1.8.0) | `RowSection`/`GridSection`; rows use full list constraints | Same as ListTemplate | Docs name it as a valid `ConversationItem` list container |
| `TabTemplate` | API 6 | 2-4 tabs, header `Action.APP_ICON` required | Tab contents may be ListTemplate, PaneTemplate, GridTemplate, MessageTemplate, SearchTemplate | Does not add row capacity; can separate e.g. History and Chat |
| `GridTemplate` | 1.0 | ≤ `CONTENT_LIMIT_TYPE_GRID` (default 6) | Grid items, not suited to prose | |

- A `Row` with `setOnClickListener` can trigger a load and `invalidate()`, or the list
  can be selectable and the index resolved (as `sessionSelection` does).
- Quota: the host limits a task to five templates; the last must be
  Navigation/Pane/Message/MediaPlayback/SignIn/LongMessage. Pushing a new `Screen`
  consumes quota; a new template counts as refresh (free) only when it is the same type
  with the same main content — for `ListTemplate`, same title, same number of rows and
  **same row titles**; changing a row's secondary text is allowed as refresh. Swapping
  titles or adding/removing rows normally consumes quota; a fixed-shape window with stable
  titles and changing secondary text is refresh-safe. `ConstraintManager.isAppDrivenRefreshEnabled()`
  (API 6) allows list content refresh without consuming steps.
- Conflict to verify on a real host: docs require the last template of a five-step task
  to be Pane/Message/LongMessage etc., yet this app's terminal screen is a `ListTemplate`.
  Whether current Android Auto hosts enforce that strictly is unverified.
- Practical shape: a dedicated history screen or a chat mode with a paged window of the
  newest N messages (N from `ConstraintManager`), a top "Load older" row that fetches the
  previous page and replaces the window, plain text in `Row.addText`, stable row titles
  for the refresh path. For parked use, `LongMessageTemplate` affords a full transcript
  without quota cost, and `TabTemplate` can separate History/Reply.

## Reusing the phone history and where the host cuts it off

- Phone `AeChatScreen` creates `ChatState(client, session.id, cache)`, so `historyLimit`
  defaults to `CHAT_HISTORY_LIMIT = 100`, and the phone passes `FileChatCacheStore`.
  `ChatState` loads cache first, asks the bridge for a hash and the latest window, and
  merges; the cache keeps older pages plus the tail. The bridge caps one request at 200
  raw messages (`OPENCODE_MESSAGE_LIMIT_MAX = 200`).
- There is no "load older" in the phone UI either: `BridgeClient` exposes only
  `history(sessionId, limit)` and tail updates via `after`. The bridge already supports
  backward pages via `GET /sessions/{id}/history?limit=N&before=<opaque cursor>`
  (`history_page`, routed in `bridge.py`), but no shared client method calls `before`.
  Deeper history needs a new client/state method for `before` or a higher limit.
- Phone rendering to reuse: reversed `LazyColumn`, `messageSenderLabel`, rich Markdown.
  For car surfaces there is `markdownToPlainText()`, already used for notification
  bodies, ideal for `Row.addText`/`CarMessage` bodies; `markdownPreviewInlines` can build
  short previews.
- Cutoffs in order: (1) car `ChatScreen` requests only 10 messages; (2) `recentMessages`
  takes the last 10; (3) `ListTemplate` truncation caps a `ConversationItem` at 10
  messages and charges 1+message slots against 100, keeping the newest; (4) host
  `CONTENT_LIMIT_TYPE_LIST` decides how many items are shown (minimum 6), row secondary
  text truncated to 2 lines while driving; (5) `ConversationItem` is designed as a
  preview (docs recommend ≤5 messages); (6) CarText never renders Markdown, so raw
  Markdown symbols show unless converted with `markdownToPlainText`.

## Bottom line

- A `ConversationItem` cannot deliver a visible history: at most 10 newest messages by
  library rule, host-rendered as a messaging card with play/reply, no click hook, docs
  recommend 5 messages. Removing the 10-message fetch cap helps only up to those limits.
- Viable directions with 1.7.0 and the existing shared code: (a) raise the history limit
  in `ChatScreen` and add a read-only history template — a `ListTemplate` of `Row`s
  (plain text via `markdownToPlainText`, newest window sized to `ConstraintManager`),
  with a "Load older" row backed by the bridge's existing `?before=` endpoint and a new
  `BridgeClient` call; (b) keep `ConversationItem` for the reply surface but open a
  read-only history screen from the session list/chat screen; (c) parked reading via
  `LongMessageTemplate` (parked-only, no quota cost). Reuse `ChatState` with
  `CHAT_HISTORY_LIMIT` and the existing `FileChatCacheStore` in car `ChatScreen`.
