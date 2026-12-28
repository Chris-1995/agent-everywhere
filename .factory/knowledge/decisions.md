# Decisions

## Vision (summary; full text in STRATEGY.md)

The conversation runs through the owner's opencode server with agent `general` and its
knowledge base. No outside model leads it; a fast speech model may later answer small talk
and hand over. Every sentence carries a channel card (device, released inputs, outputs,
rules). Speech stays local (Vosk, Piper) as long as quality carries; a cloud fallback needs
a spending ceiling. Sessions are the record; devices are interchangeable views of them. One
codebase: Android first (phone and car), desktop later. Project knowledge travels with the
code. Not an Alexa skill, not a phone service, not an account service, no speaker
recognition, no cached answers.

## Product decisions (docs/decisions.md, 2026-11-28..29)

- E1: No Alexa skill. The Echo may read announcements at most.
- E2: The agent remains the brain; no realtime model leads the conversation.
- E3: Sessions (list, create, resume, delete) instead of one fixed conversation.
- E4: Inputs belong to the session; chosen when it starts or resumes, not guessed from sensors.
- E5: Accompany the wait (receipt, interim, answer sentence by sentence). The car slice
  dropped interim messages (K8 out).
- E6: Speech local on the Pi: Vosk for recognition, Piper for output; swap one part only if
  quality falls short.
- E7: Android first, phone and car together, then desktop.
- E8: Kotlin with Compose Multiplatform; the car module is Android (Car App Library).
- E9: GitHub Actions builds Android, 2,000 minutes per month on private repositories; the Pi
  cannot build Android.
- E10: Sideload the APK, no store review.
- E10 correction (2026-12-20): Android Auto does not list sideloaded Car App Library apps
  on a normal head unit; "Unknown sources" does not apply to them. The car icon needs the
  Play internal testing track (signed with the fixed keystore) or a developer head unit
  (AAWireless developer mode / Desktop Head Unit). See `docs/operations.md`.
- E10 chosen path (2026-12-20): Google Play internal testing track; the workflow builds the
  signed release AAB with API 36, the owner sets up the Play Console account and app.
- E11: Gestures later; the card keeps an empty feature field.
- E12: Project knowledge lives in the repository (`docs/` plus the MCP search in `tools/mcp/`).
- E13: MIT license.

## First slice (issues #1–#4, 2026-12-08..18)

- Two screens: head unit shows sessions, chat and decisions as `ListTemplate` and takes
  Google voice input; the mounted phone shows the decision page. No page on the head unit:
  Android Auto renders templates only while driving, and parked categories have no browser
  for Android Auto.
- No own speech output and no interim messages in this slice.
- Testing without a car uses Google's Desktop Head Unit on the developer's computer.
- Answer text: assistant messages carry `content[]` parts; answer is the join of parts with
  `type == "text"` (`reasoning` also has `text`, never show it). Trigger with `prompt`, wait
  with `POST /api/experimental/session/<id>/wait`. `time.busy` is a stale timestamp, not a
  running flag (#2).
- Decision card contract (#3): the agent sends the card as JSON to `POST /sessions/<id>/card`;
  the bridge stores it per session and serves `GET /sessions/<id>/card`, gzip when the client
  sends `Accept-Encoding: gzip`. Fields: `title`, `subtitle`, `questions[]` with `id`,
  `label`, `options[]` (`id`, `label`, optional `hint`), optional `recommended`. No cap.
  Answers go to `POST /sessions/<id>/decision`; the first answer per question wins (identical
  repeat dropped, conflicting answer 409); `end: true` closes the card. Lavish is not in the
  decision path; phone and head unit render the same card.
- App skeleton (#4): modules `shared` (Kotlin Multiplatform: models, bridge client, state),
  `app` (Compose Multiplatform; phone now, desktop later), `car` (Android library with
  `CarAppService` and templates; depends on `shared`, not Compose UI, and gets
  `compose.runtime` transitively through it). The phone APK packages
  `app` and `car`.
- Car chat uses `ConversationItem` in a `ListTemplate` (not `MessageTemplate`, which is a
  single message); category `androidx.car.app.category.MESSAGING`, `minCarApiLevel` 7.
  Waiting: session and decision lists use `setLoading(true)`; since #139 a running chat
  turn keeps the loaded template and shows the one-line activity row, then `invalidate()`
  when the answer or activity arrives; `onGetTemplate` builds from cached state only,
  network runs in coroutines.
- Voice: the host's reply affordance calls `ConversationCallback.onTextReply(text)`;
  `MessagingStyle` notifications with reply `Action` and `RemoteInput` are required by the
  category. Both call one shared send, text unchanged, no second confirmation.
- History goes through the bridge, never directly from opencode.
- Setup decisions (2026-12-18): package `de.hohlbein.agenteverywhere`; fixed keystore lives
  at `/mnt/oc-storage/keystore/android.jks` (not in git, not served) and in GitHub Actions
  secrets; workflow builds the APK, the Pi fetches it with `gh run download`, installs over
  USB with `adb install -r`, and the APK is also downloadable over the Tailnet from
  `/mnt/oc-storage/agent-everywhere/agent-everywhere.apk` on port 8446 through
  `bin/download-link`; bridge runs as systemd service `agent-everywhere.service`
  on `127.0.0.1:8787` behind `tailscale serve` HTTPS port 8445
  (`https://opencode-server.tail310833.ts.net:8445`), fixed in the app.

- Design system (#30, 2026-12-18): `design/agent-everywhere/` (`tokens.json` as truth)
  is the design source for phone and car. `shared/DesignTokens.kt` mirrors it and the
  Python tests fail on drift; `app` builds `AgentEverywhereTheme` from it, the launcher
  is the adaptive icon from the design assets. Session kind (`general`, `decision`,
  `work`, `factory`) is derived by the bridge: `decision` for an open card, `factory`
  for a session directory under the software-factory workspace (`/mnt/oc-storage/factory`;
  factory `opencode run` sessions have no agent), else the agent name, else `general`.
  The kind maps to the four session icons in one shared mapping.
  Car templates use token colours on icon tint where the API allows; the host draws
  the rest. Status tokens `success`/`warning`/`danger` are ready for #28.

- Connection status (#28, 2026-12-18): bridge and VPN indicators sit in the header end
  actions on the sessions, chat and decision list. Header end actions stay icon-only (the
  Car App Library action strip allows at most one titled action and labels would squeeze
  the screen title); the offline text is a status row at the top of the list, the
  compromise the issue allows. `shared/ConnectionStatus.kt` models bridge
  `CONNECTED`/`CHECKING`/`OFFLINE` and VPN `CONNECTED`/`OFFLINE`; a missing VPN transport
  forces both offline. A failed session load no longer adds a "Could not reach the bridge"
  row; unreachable shows `Bridge offline`, while a reachable bridge HTTP error
  (`BridgeResponseException`) keeps the bridge connected and shows its failure row. Only
  transport failures mark the bridge offline. VPN changes arrive through a default network
  callback that calls `invalidate()` and retries on VPN return when a screen is not loaded
  or still has a stale offline flag from a failed send or decision. Compromise (#28
  round 3): the car host renders header action icons statically and never starts an
  `Animatable` drawable, so the checking bridge stays a static amber glyph (broken deck)
  instead of pulsing.

- Shared conversation and decision state (#45, 2026-12-19): `ChatState` and `DecisionState`
  live in `shared/commonMain` so phone and car use the same transitions; the car screens
  are thin wrappers that call `invalidate()`, and car templates stay unchanged. The
  `unreachable`/`loaded` flags and `shouldReloadOnVpnReconnect` live in shared code; shared
  tests cover both state classes and the reconnect rule.

- Car new session (#50, 2026-12-19; local-list switch #113/#116): the car session list
  shows a selectable `New session` row at the top and no longer creates automatically on
  an empty list. Creation goes through the shared `createSession(title = "", channel =
  "car", device = "android-auto", agent = "general")`; the blank title lets opencode name
  the session from the context, and the new chat opens immediately while the session is
  added to the device-local list. Creation errors appear as a row and keep the list and
  retry row usable; the existing loading, error and connection-status rows stay. Shared
  `SessionsFlow` plus template tests cover the flow.

- Phone connection status (#48, 2026-12-19): `VpnWatcher` and the `ic_status_*`
  drawables moved into `shared/androidMain` (`StatusIcons.kt`, `statusTone` in
  `ConnectionStatus.kt`) so car and phone share one status model, colour tone mapping and
  icon set; car header behaviour is unchanged. The phone uses a persistent
  `rememberVpnConnection` watcher and danger-coloured `Bridge offline` / `VPN offline`
  pills from `ConnectionStatus.of` (no VPN forces both offline). Transport-failed phone
  screens show the offline status instead of an error row; VPN reconnect runs the shared
  `shouldReloadOnVpnReconnect` rule to retry a failed load and clear stale unreachable
  flags without replaying a failed send or decision; a retry shows checking while the
  load runs, and a decision card reload keeps the user's pending selections.

- Session delete (#51, 2026-12-19; superseded by local list #113/#116): phone row removal
  and car `ConversationItem` action both ask for confirmation first, including for sessions
  with an open decision card. Removal is local only: only the device-local list entry and
  its chat cache are removed, the server session is never deleted from the app (no DELETE
  call), and no new session is created automatically when the list becomes empty. A reload
  requested during an in-flight load is queued and the stale response is discarded, and
  local list mutations are serialised with a generation bump so a removed row cannot
  reappear. The low-level `BridgeClient.deleteSession` mapping (2xx/404/error) remains
  unused by app flows. No bulk delete, no undo.

- Phone session list (#49, 2026-12-19; local-list switch #113/#116): the phone list loads
  the device-local session ids and refreshes their metadata from the server (list first,
  then aggregate previews `sessionsWithMessages(limit = 10, historyLimit = 5)`), shows the
  shared kind icon and a latest-message preview per row, reloads on return and by
  pull-to-refresh, and routes a decision-kind session to the decision page (with back to
  the list) while other sessions open the chat; a `session_id` intent extra routes through
  `PhoneApp` as a decision session and adds it to the local list. A fresh install starts
  with an empty local list and shows the `+ New Session` row without auto-creating; an
  unreachable bridge keeps the known local list (even empty, with `+ New Session`) and the
  `Bridge offline` status with a Retry action, without an error row.

- Phone initial load (#81, 2026-12-19): the initial load shows only the centered content
  spinner (`sessions_loading`) while the header and connection status stay visible. The
  pull-to-refresh overlay indicator is disabled (#71); an explicit pull gesture still
  triggers the reload, which shows the `sessions_reloading` row. The
  `initialLoad_showsOneSpinner_andKeepsHeader` E2E test checks one indeterminate spinner
  plus the header and `VPN offline` status pill, and
  `pullToRefresh_showsContentIndicatorOnlyDuringGesture` checks the content row and one
  spinner while the gesture load is in flight.

- Phone messaging notifications (#52, 2026-12-19): the phone reuses the car
  `MessagingStyle` notification helpers and `NotificationReplyService` through the
  `app` module's `car` dependency; channel `messages` is ensured by
  `ensureMessageChannel` in `MainActivity`, phone chat posts the answer after a
  successful send and notification replies use the same shared `sendReply` path.
  Tapping a notification opens the session (chat or decision) in the app via
  `session_id` / `session_title` / `session_kind` extras and `PhoneApp(initialSession)`;
  a legacy `session_id` without kind still opens the decision page directly. The
  service wraps send and notification post in `receiveNotificationReply` so failures
  neither crash nor leave it started.

- Session loading performance (#78, 2026-12-20): to cut the ~13 s phone list load, the
  bridge got an aggregate `GET /sessions?history=N` response that fetches previews
  concurrently and caches them by session `updated` (invalidated on say/decision/delete,
  late older/invalidated fetches skipped, cache pruned to current list). The HTTP client
  uses the aggregate request and falls back to per-session history only for an older
  bridge; `SessionsFlow` discards stale list and preview responses by generation after a
  queued reload or a session creation, and `previewsLoaded` never drops a row created
  while the aggregate request was in flight. The phone shows rows from the list request
  (#69) and fills all previews from the aggregate request (#78), so no per-session
  `/history` calls remain; presentation changes stay in #69 and elapsed time is #78.
  Derived titles for blank/generic sessions are cached by `updated` in the same cache
  and fetched in the same pool, so blank-title lists no longer pay one serial history
  call per session. Bridge-side harness is committed at `tools/session_load_timing.py`
  (2026-12-20: 5.26 s list + 10 serial `/history` vs 0.95 s aggregate cold / 0.48 s warm
  and 1.42 s phone two-phase cold for 10 sessions at 0.47 s opencode latency;
  `--blank-titles`: 5.76 s vs 1.42 s cold / 0.48 s warm and 1.92 s two-phase;
  `SessionLoadTimingTest` checks both with a shorter delay). The same 10-session/470 ms fixture through the real
  `HttpBridgeClient` against a loopback fake bridge measured on the Pi 2026-12-20:
  5.04-5.09 s legacy serial vs 476 ms aggregate cold and 7 ms warm. The instrumented
  `PhoneE2ETest.sessionLoadTiming_comparesLegacySerialWithAggregate` records legacy,
  aggregate cold/warm and UI first-row/all-preview timings on the emulator or phone and
  writes `session-load-timings.txt` into the E2E results artifact.

- Desktop target (#53, 2026-12-19): a Compose Desktop module (`desktop`) uses the shared
  bridge client and state (`PhoneSessionsState`, `ChatState`, `PhoneChatUi`,
  `DecisionPageState`, `ConnectionStatus`) with the notebook channel and design tokens.
  `shared` adds a `jvm("desktop")` target and moves `HttpBridgeClient`, the
  `ioDispatcher` actual and the neutral Compose screens/theme/icons/status pills
  (`shared/jvmCommonMain/.../ui/`) into `jvmCommonMain`; phone and desktop render the
  same screens while Android-only pieces (speech, WebView, notifications, drawables,
  VPN watcher) stay at the app edge. `SessionsFlow` and `DecisionPageFlow` in
  `commonMain` hold the shared load/create/delete and card load/select/send flows, with
  `commonTest` coverage. Desktop settings validate the bridge URL (http/https scheme and
  host) and fall back to the default; the channel is passed on `createSession` and set
  on resume through the shared client, and `bridge.py` preserves a stored device/feature
  when a channel update omits them; no desktop speech pipeline yet.

- Phone reload indicator (#71, 2026-12-20): the phone session list shows one
  `Reloading sessions` row in the content flow between the header and the list during a
  reload and disables the `PullToRefreshBox` overlay indicator, so it never covers the
  header or `+ New Session`. The phone status pill spells out `Bridge checking` (the car
  stays icon-only) so reconnecting, reloading and `Bridge offline` are distinguishable.
  Debug builds accept a `vpn_connected` intent extra for the E2E status-pill screenshots.

- Session creation target (#79, 2026-12-20): the bridge creates sessions in an explicit
  OpenCode project directory (`AGENT_EVERYWHERE_SESSION_DIRECTORY`, default `/home/pi/code`,
  set in the systemd unit) and sends it as `location.directory` on `POST /api/session`
  instead of inheriting the bridge process's working directory. A phone session therefore
  lands in the project the owner opens in OpenCode with the same session ID and appears in
  the app without a restart; `GET /api/session` stays global so sessions from other
  projects remain listable and openable. Covered by Python tests for the create payload,
  the environment override, cross-project listing and the service unit config.

- Phone local removal feedback (#83, 2026-12-20; #113/#116): the pull-to-refresh overlay
  indicator is disabled (#71) and reloads show the content `Reloading sessions` row. The
  row overflow opens `Remove from list`; confirming removes only the local entry and its
  chat cache, with no server DELETE and no deleting-row state. Kept separate from #71
  (indicator placement and status pill separation).

- Phone session titles (#75, 2026-12-20): phone session rows and the chat header show no
  title at all while the title is blank, and shared dialogs/notifications never substitute
  `(untitled)` or `Voice session`; `HttpBridgeClient` parses a missing title as blank.
  The bridge keeps an empty title from opencode and, only when that stays blank after a
  user message, derives a fallback from the first non-empty user line (context card
  stripped, 60 chars max); a named opencode title always wins, except the old generic
  placeholders `Voice session` / `Voice chat` (trimmed, case-insensitive), which count as
  blank. Car templates also leave a blank title blank: blank headers omit the title and
  use `Action.BACK` as start header action, and the delete-confirmation row is skipped,
  because AndroidX Car App `Header`/`Row` builders reject empty titles. The phone E2E
  fake keeps a
  blank created title and derives its title on the first message like opencode, covering
  the blank-before, real-title-after flow. The phone E2E `launchActivity` waits for the
  activity window to gain focus before interacting, because Android refuses clipboard
  (paste) and IME actions until the launch transition has settled.

- Title write-back (#147, 2026-12-21): when a blank/generic opencode session gets a
  content-derived title (first user line, context card stripped, max 60 chars), the
  bridge reads `GET /api/session/<id>` to confirm the title is still blank/generic, then
  writes it with `PATCH /api/session/<id>` `{"title": ...}`, once per session, never over
  a named title. `GET /sessions` returns the same title from one `_TITLE_STATE` map at
  once; the first `say` or decision answer derives the title from the session history.
  `POST /sessions` with a non-empty title passes it through and marks it settled, so the
  first message does not replace it.

- Session kinds and factory runners (#76, 2026-12-20): real software-factory sessions run
  `opencode run` without a session agent, so the bridge classifies any session whose
  `location.directory` lies under the software-factory workspace
  (`/mnt/oc-storage/factory`; override `SOFTWARE_FACTORY_WORKSPACES`) as `factory`, after
  the open-decision-card rule and before the explicit agent name. The shared chat header
  shows the session kind icon; history keeps the assistant message `agent` field and
  `messageSenderLabel` names assistant turns from session kind, then message agent, then
  `Agent`. Python tests cover null agent, a realistic factory runner payload, a plain
  no-agent chat outside the workspace and an open decision card on a factory session.

- Long turns and quiet disconnects (#80, 2026-12-20): `/say` posts the prompt and lets a
  background thread wait for the turn and read history, retrying a timed-out `wait` call.
  The HTTP response returns the old 200 answer when the turn finishes within a short grace
  period, otherwise 202 pending with a `turn` id; `GET /sessions/<id>/turn?turn=<id>` polls
  it, and a pending turn saved under `turns/` resumes its monitor after a bridge restart.
  The client's `say` polls automatically, so existing chat and notification-reply paths do
  not change. Client disconnects on write (`BrokenPipeError`/`ConnectionResetError`) are
  swallowed in `_send` and in the server's `handle_error`, so they no longer print
  tracebacks or look like a crash.

- Phone permanent status icons (#74, 2026-12-20): both bridge and VPN indicators stay
  visible in the top-right corner of the session list, chat and decision screens in every
  state. `statusIndicators(status)` in `ConnectionStatus.kt` always returns both kinds
  with label, tone and pulse flag; connected has no label and uses the success tone,
  checking shows `Bridge checking` (warning), offline shows `Bridge offline` /
  `VPN offline` (danger). `AeStatusIndicators` renders labels to the left of fixed-size
  icon pills, so labels grow leftwards and the two icons keep their bounds when the state
  changes. `DecisionPage` passes the debug `vpn_connected` override through to the shared
  decision screen so E2E can check the connected state there too.

- Phone delete confirmation dialog (#82, 2026-12-20): the phone/shared delete dialog is
  `AeDeleteSessionDialog`, a `BasicAlertDialog` around its own `Surface` styled from
  `AeDeleteDialogStyle` instead of the default Material3 look: `Radius.Large` shape,
  `surfaceRaised` container, no tonal elevation, `Space4` horizontal window inset,
  `widthIn(max = 480.dp)`, `Space6` content padding, title/body in the dialog title and
  body styles with ink/inkMuted, and a weighted action row with `OutlinedButton` Cancel
  and `dangerSoft`/`danger` Delete at `Space3` gap. Material3 `extraLarge` maps to
  `Radius.Large`; `Radius.Full` stays reserved for pills and round icon buttons. The
  phone E2E delete tests assert the shape tokens and padding/wrapping directly against
  the tagged Surface, keep the screenshots, and cover a 1.5x system font scale whose
  previous scale is written, read back and restored with failures reported.

- Phone streamed preview (#106, 2026-12-20): while a turn is pending the phone shows the
  assistant's growing text instead of only the waiting indicator. The bridge polls the
  running turn's history (`PARTIAL_POLL = 0.5 s`) and returns `partial` in the 202 pending
  response using only `content[type=text]` parts, so reasoning and tool text never leak;
  done and failed responses keep their old shape. `HttpBridgeClient` reports partial text
  through a `say` callback, clears it on a transport retry, and `ChatState.partialAnswer`
  holds it outside `messages`; the final reply replaces the preview with the complete
  answer and timestamp, and failure clears it. The car templates keep the waiting template
  (phone-only preview). Superseded by #139: a running car turn keeps the loaded chat
  template with the one-line activity row instead of the waiting template.
- Phone chat history window (#105, 2026-12-20): opening a chat loads the last ten visible
  user/assistant messages (`CHAT_TURNS = 10`), not the last ten raw opencode entries. The
  bridge's `/history?limit=N` asks opencode for a bounded overfetched raw window
  (`max(4*N, 20)`, doubling up to `HISTORY_RAW_MAX = 200` only when fewer than N
  visible messages result) and
  drops a leading mid-answer assistant fragment, so ten visible messages arrive without
  fetching the whole session history. Consecutive assistant steps of one turn are joined
  into one complete answer message; blank tool/reasoning-only assistant steps neither
  create a message nor consume the ten-message budget. Shared `ChatState` filters blanks
  on load and send, and `phoneChatMessages` keeps its markdown/filter pass. Covered by
  bridge tests for overfetch, joining and long multi-step growth plus
  `ChatStateTest`/`PhoneChatUiTest`; car `recentMessages` shares the ten limit. #107 below
  widens the phone fetch to 100 cached messages and keeps all loaded pages; the car still
  requests `CHAT_TURNS = 10`.

- Phone chat cache (#107, 2026-12-20): `ChatCacheStore` (commonMain) with a JSON file per
  session in `FileChatCacheStore` (jvmCommonMain) keeps all loaded chat messages and the
  bridge history hash across restarts; phone uses `filesDir/chat-cache`, desktop uses
  `$XDG_DATA_HOME/agent-everywhere/chat-cache`. `ChatState` shows cached messages before
  the hash check, calls `GET /sessions/<id>/history/hash`, skips `/history` when the hash
  matches, and otherwise merges the returned new tail (or reset window) without duplicates
  via `mergeChatMessages`; a failed refresh keeps the cached copy, corrupt files fall back
  to the bridge, and a successful session delete from the phone or car removes the cache.
  Structurally corrupt cache files (missing or non-array `messages`, non-object entry,
  missing/blank `role`, missing/non-string `text`, non-numeric `time`) are rejected as
  corrupt instead of silently loading as an empty list. Without a cached hash
  the first open skips the hash endpoint and uses one reset request (`after=`) that returns
  the window and its hash; a reset with an empty window clears the cached tail. Messages
  match by role and time, not text or agent, so edited text and bridge-added agent metadata
  replace the cached entry instead of duplicating it; cached prefix entries that the
  incoming tail repeats are also dropped, so two local sends with a remote turn between
  them keep the remote turn and neither local turn duplicates; a continued assistant turn
  (same role, later time, text extending the cached partial) only replaces the cached
  entry as the single trailing turn (`incomingStart == 0` with
  `cachedStart == cached.size - 1`) or after earlier overlap elements already matched, so
  a later turn whose answer happens to start with the previous answer keeps the previous
  answer. `send` appends its turn directly and saves the cache while keeping the old hash,
  so the next open fetches and merges the tail (including other channels' messages around
  the turn); without a cache `send` makes no hash or history request, keeping the
  answer/notification path free of an extra round trip. Chat loads up to
  `CHAT_HISTORY_LIMIT = 100` messages and shows all loaded non-blank messages (`ChatState`
  takes a `historyLimit`; the car passes `CHAT_TURNS = 10`); `AeChatScreen` remembers a
  `LazyListState` and scrolls to the newest item when the chat loads and when messages are
  appended. The bridge hash is a double polynomial rolling hash over per-message SHA-256
  digests of the canonical full message JSON (id, full time including completed/streamed
  and content) on a fixed 100-message window, so in-place assistant text/time updates
  change the hash; prefix hashes make each window boundary check O(1), so
  `/history?after=<hash>` can fetch up to 200 raw messages and match the cached hash
  against canonical windows ending at each newer boundary quickly. Long sessions whose
  window slid still get only the new tail, and the whole matched tail is returned rather
  than cut to `limit`; it follows the #105 visible rules (joined assistant turns, leading
  fragment dropped on a reset window, an assistant run included whole when the prefix ends
  mid-answer, empty messages for `limit=0`). Phone E2E clears `filesDir/chat-cache`
  around each test and covers reopen-from-cache plus a new-tail refresh without duplicates
  and a long cached chat reopening scrolled to its newest message.
- Older messages in the chat UI (#141, decisions #112/#114/#115, 2026-12-22):
  pulling at the very top of the shared chat loads the next older page (requested
  `limit=20`) with the classic pull-to-refresh loading indicator and prepends the
  returned visible messages oldest-first. `ChatState` walks the bridge `before` cursor
  from newest when no cursor is known yet, deduplicates the overlapping page
  boundary by role and time (assistant text may update, user text must match) via
  `mergeOlderMessages`, keeps the existing history hash, saves all loaded pages and the
  cursor/exhausted state to the same cache, and exposes `hasMoreOlder`/`loadingOlder`;
  the `Start of session` hint shows once no older page remains. The car chat gets a
  `Load older messages` row (a disabled loading row while fetching) and a separate
  pushed `ChatHistoryScreen` with a read-only ListTemplate-of-Rows window over the loaded
  pages (paged with Earlier/Newer rows within the 100-item limit; `Start of session` only
  when all loaded messages fit) so host back returns to the chat; the ConversationItem
  keeps the newest ten messages that ListTemplate can render. Shared pager and client call
  live in `shared`; phone and desktop share the Compose pull gesture, mounted only while
  an older page exists.
- Shared Markdown renderer (#127, #129, #135, 2026-12-21): chat uses a custom Compose
  renderer on `org.jetbrains:markdown:0.7.18` (`GFMFlavourDescriptor`) in `shared`, with a
  pure block/inline model (`MarkdownModel.kt` in commonMain) and token-styled Compose
  rendering (`AeMarkdown.kt` in jvmCommonMain). Supported blocks: headings, paragraphs,
  nested lists, blockquotes, inline code/emphasis/strikethrough, fenced code blocks with
  language label/copy button/horizontal scroll, tables with wrapping cells and horizontal
  scroll, and links. `phoneChatMessages` no longer strips Markdown, so streaming partial
  answers render through the same path. Link taps open the shared chooser ("Open in
  browser" / "Open in app"); phone opens in-app web links in its WebView overlay and other
  links with `Intent.ACTION_VIEW`. Session previews format inline Markdown on one line
  (Q15 B); notifications stay plain via `markdownToPlainText`. Desktop app view is out of
  scope while shared code stays platform-neutral.
- Markdown images, SVGs and interactive elements (#137, 2026-12-22): `MarkdownInline.Image`
  keeps URL and alt text, rendered by `AeMarkdownImage` (network/data URIs, PNG/JPEG decoded
  through per-platform `decodeImageBytes`, `.svg` and `data:image/svg+xml` parsed with
  `parseSvg`). Inline/block SVG (`<svg>…</svg>`, including single-line HTML_TAG paragraphs)
  parses in commonMain (`MarkdownSvg.kt`: viewBox, rect/circle/ellipse/line/polyline/polygon/
  path/text, fill/stroke/opacity, simple translate/scale/rotate transforms, `currentColor`)
  and draws natively on a token-styled Compose canvas (`AeMarkdownSvg.kt`), no WebView or SVG
  dependency. HTML fragments with `<input type=radio|text>`, `<textarea>` and `<button>`
  become `MarkdownBlock.Interactive` items via `parseMarkdownInteractive`; `AeInteractiveBlock`
  renders Material3 controls with `AeTheme`/`DesignTokens`, and `MarkdownControlState` in
  commonMain tracks radio selection, text values and the last pressed button (`apply` of
  `MarkdownControlEvent`); `AeMarkdown` updates local state and optionally forwards events via
  `onControlEvent` (also on `AeChatScreen`). `commonTest/MarkdownExtrasTest.kt` covers image/SVG/
  control parsing and interaction state. Only markup outside code spans is promoted: SVG
  fragments split a paragraph into text/SVG blocks preserving prose and multiple SVGs;
  controls require the paragraph to start with markup; repeated interactive keys/groups per
  message are namespaced. `AeChatScreen` hoists per-message control state across LazyColumn
  disposal and button presses send their label through the normal chat send path unless a
  caller supplies `onControlEvent`; with the form state the sent prompt includes selected
  radio labels and text box values (`markdownControlPrompt`). Round 3 also keeps affine
  SVG transform matrices in source order, resolves common CSS named colours, defaults SVG
  fill to `currentColor`, clips the SVG canvas, caches loaded images per URL at screen
  level and decodes data URIs off the main thread with a size cap.

- Round 4 (#137, 2026-12-22): SVG text is measured in SVG user units (`Density(1f)`) so
  the canvas scale applies once at every screen density; numeric `font-weight` is clamped
  to 1..1000 (non-numeric keeps the inherited weight); unsupported paints such as
  `url(#grad)` fall back to `currentColor`. Supported SVG styling is presentation and
  inline `style` attributes plus inheritance; `<style>` blocks and CSS class selectors are
  not resolved (recorded in `docs/decisions.md` E14). The tag-end scanner and attribute
  parser live once in `MarkdownSvg.kt` (`findTagEnd`, `parseAttributes`) and are used by
  the Markdown, interactive and SVG parsers. `parseMarkdownInteractive` emits label text
  before a text field/textarea/button inside `<label>`, remembers a `label for="id"`
  until its matching radio or text input arrives (radio label, text placeholder), and
  `AeMarkdownImage` always stores the loaded state locally so eviction from the 32-entry
  cache cannot leave "Loading image" behind. `desktopTest/AeChatControlTest.kt` covers
  `messageControlStateKey`, the event-to-button-prompt path and the image cache cap.

- Device-local chat list (#113, #116, 2026-12-21): the main session list is a
  device-local list of session ids in app storage (survives restarts, not synced; fresh
  install starts empty, no auto-create). Opening, creating or picking a session via Add
  Existing adds it automatically; Add Existing adds and opens in one step. Metadata
  (title, preview, time) is cached for offline display while the server session remains
  the conversation source of truth. All app deletion is local only (`Remove from list`
  in the overflow, swipe/confirm delete removes only the local entry); server sessions
  are never deleted from the app. Add Existing lists all server sessions newest first
  with title search, title/kind/preview/time rows and 20-per-page loading.

- Phone model picker (#138, 2026-12-22): the chat shows a compact chip above the composer
  with the current model name; tapping opens an overlay with a search field, up to five
  recently used models at the top and the remaining enabled models grouped by provider.
  Model and variant are selectable (default variant when none chosen), the current model
  and variant are marked, and selecting switches only the current session through the
  bridge; new sessions keep the server default. Loading and error states are shown, and
  the chip is disabled while bridge or VPN is unavailable. Phone and desktop share the
  Compose UI; Android Auto is a separate issue.

- Background activity box (#139, 2026-12-22): while a turn runs the chat shows a light
  grey box under the newest message with the latest tool's readable label and short
  input (up to 3 lines, no reasoning or tool output); without a tool it shows a spinner
  and `Denkt nach…`, and outside a turn (also after the final answer or a failure) it is
  hidden. Activity comes from the pending turn response and the pending-turn endpoint;
  history messages keep the latest activity but a pending turn without a tool shows
  `Denkt nach…` rather than an older tool. Phone and desktop share the Compose box,
  Android Auto shows a one-line activity row. The bridge `pendingTurn(sessionId)` reads
  `GET /sessions/<id>/turn` and returns a `PendingTurn(activity)` only while the turn is
  pending, so a chat opened during a turn started elsewhere shows the box. While a turn
  runs elsewhere the shared `ChatController` polls `pendingTurn` each second (the car
  `ChatScreen` keeps its own loop) and reloads history when it ends, including a reachable
  HTTP error such as the bridge's 502 for a failed turn;
  only transport failures are retried. A rejected HTTP send (409) re-queries
  `pendingTurn` so the box stays visible. A car
  conversation reply goes through `ChatState.sendWithOutcome` and steers into a running
  turn; only a failed send shows a `CarToast` with the error instead of dropping the text.

- Phone session list UI (#140, 2026-12-22): `+ New Session` and `Add Existing` sit side
  by side as equal-width actions (New Session `primarySoft`/`primary`, Add Existing
  `secondarySoft`/`secondary`); both disable and gray out when bridge or VPN is offline
  (`ConnectionStatus.offline`). Add Existing is a paged popup over server sessions newest
  first (20 per page, prefetch near the end, `HttpBridgeClient`/`Session` carry `updated`
  and `pages`), with title search, title/kind icon/preview/time rows, loading, empty and
  error/retry states; picking a row adds it to the local list, closes the popup and opens
  the chat through `SessionsFlow.addExisting`. Rows support swipe right-to-left to reveal
  a red `Delete` action that opens the same local-removal confirmation dialog; the
  overflow `Remove from list` stays for accessibility, and no server DELETE is sent. A
  session with a Lavish page (non-empty `pages` or cached `page`) shows a page indicator
  in the list.

- Car Lavish pages (#143, 2026-12-23): the bridge converts Lavish HTML on demand to a
  conservative six-row `CarPage` model instead of trying to render arbitrary
  HTML/JS/SVG. Supported blocks are rendered with List/SectionedItem/Pane/Message/
  Search templates; unsupported blocks produce a short summary plus the phone hint.
  Car interactions are validate-and-forwarded as Lavish prompts to the agent, and the
  car refreshes the model after the input screen returns. Text boxes use the host
  speech-to-text in `SearchTemplate` with the keyboard off by default, reached from a
  microphone entry row at the bottom of the page.

- Car model picker (#144, 2026-12-23): Android Auto gets the model picker as a
  `SearchTemplate` list reached from a `Model` row in the chat. The list shows recently
  used models on top, provider groups below, marks the current model and variant, lists
  variants as selectable rows (the model row picks the default variant), and uses the
  host search field for voice filtering; a search submit with exactly one matching
  model selects it unless it is already current. Switching goes through the shared
  `ModelPickerFlow` for the current session only and keeps recents in the car's
  `model-recents.json`, matching the phone picker; no global default change.

- Car Add Existing (#145, 2026-12-23): the Android Auto session list gets an `Add Existing`
  row (disabled while offline) that opens a `SearchTemplate` over server sessions newest
  first, using the shared `AddExistingFlow` paging/search. Picking a row adds the session
  to the same device-local list store as the phone, closes the picker and opens the chat
  or decision screen; local removal still never deletes server sessions. Rows stay within
  the host's six-item budget, with a search-to-narrow hint when the list is truncated;
  long titles/previews are laid out as given (the host wraps/clips).

- Phone foreground bridge watch (#199, 2026-12-23): a persistent foreground service
  (`PhoneWatchService`, special-use type, low-importance notification with stop action)
  owns the watch loop in its own scope, polls idle sessions every 10 s and pending ones
  every 1 s, and holds the partial wake lock only while a turn is pending, not timed out,
  and the bridge is reachable. It polls `pendingTurn` for the device-local sessions and
  compares the latest history answer on every poll without a pending turn, so a turn that
  finishes between two idle polls is still noticed; a 5xx history response keeps the
  pending turn for the next poll. Answers are deduped by session/time/text in a durable
  `postAnswerNotification` ledger so chat, notification reply and service paths never
  notify twice. Bridge/VPN outages and a pending turn older than 5 minutes are visible
  states/notifications. Battery exemption is explained in an in-app dialog reached from a
  banner below the sessions header only when not granted; `POST_NOTIFICATIONS` stays
  requested only when missing.

- Non-blocking composer (#201, 2026-12-23): decision #195 chose option C, every message
  goes to opencode immediately and opencode decides. `ChatState.send` no longer refuses
  while `waiting`; `sending` counts concurrent sends and `waiting` is derived from it, so
  send and microphone stay enabled and five or more messages can be in flight. The bridge
  keeps its one turn per session: a prompt during a pending turn is forwarded to
  `/api/session/<id>/prompt` and answered 202 with that turn (opencode steers by default
  or queues). A second prompt waits up to 10 s for the turn lock instead of failing; the
  app retries a 409 up to 20 times without an error row (each attempt can wait 10 s for
  the lock plus 0.5 s delay, roughly 220 s worst case). The pending list is opencode's inbox mirrored
  through `GET /sessions/<id>/inbox`: `ChatState.pending` refreshes on chat open and every
  second while a turn runs, Edit cancels the inbox item and puts its text back into the
  composer, Cancel deletes it (`DELETE /sessions/<id>/inbox/<item>`). Cancelling a pending
  row suppresses its in-flight result: a steered reply carries the opencode user message
  id (`user_id`, the inbox item id) and matches by id; without it (older bridge) typed
  follow-ups match on trimmed prompt text (the bridge trims prompts), an audio follow-up
  matches only when it is the sole pending row because its local transcript is empty.
  A send made while a turn runs elsewhere counts as a follow-up too. Because the list
  lives in opencode, leaving the chat and coming back shows the same pending messages.
  Pending rows carry only the user text (context card stripped, non-user inbox entries
  skipped), and a replaced finished turn stays pollable for an hour so a send accepted
  during a burst is not failed by a 404 from the turn poll. The optimistic bubble and
  its states are #202. Round 14: a steered response carries the inbox arrival time, so
  `ChatState` marks a sent user message provisional and `HistorySync` drops it in favor of
  the delivered history message; buffered send completions append in local send order; the
  bridge caches inbox reads for 2 s with invalidation on send/cancel/turn end.
- Phone locked-screen answer notification (#200, 2026-12-23, decision #183): the answer
  card stays the car `MessagingStyle` helper, now `VISIBILITY_PUBLIC` so the answer text
  shows on the lock screen, one notification id per session so a second answer updates
  the same card, and it re-alerts on every answer (no `FLAG_ONLY_ALERT_ONCE`). `VisibleChat`
  suppresses the card while that session's chat is resumed, and `SessionPresence` cancels
  it when the session opens (chat or decision), so opening marks it read. The phone chat
  no longer posts a card for answers it already shows; the foreground service (#199) and
  the lock-screen reply service do. Replying from the lock screen uses the same
  `NotificationReplyService` and shared `sendReply` as the car.
- Car read-only chat history (#164, 2026-12-23): the car chat stays a selectable
  `ConversationItem` list for replying, but tapping the conversation or the `History`
  row opens a separate read-only `ChatHistoryScreen`/`buildChatHistoryTemplate`
  list of plain-text Rows (newest messages first, sender via `messageSenderLabel`;
  Markdown stripped via `markdownToPlainText`). The window size comes from
  `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)` with fallback 6 (cap 100),
  and never sends more rows than the limit. A top `Load older` row (stable title and row
  count while loading, disabled during fetch) calls `ChatState.loadOlder()` through the
  bridge `?before=` cursor and replaces the window with the previous page without
  duplicates; `Start of session` replaces it when no older page remains, and errors ride
  as secondary text to keep refresh/template quota stable. `ChatScreen` lifts the car
  ten-message fetch cap to `CHAT_HISTORY_LIMIT` and uses `FileChatCacheStore`. Back
  returns history -> chat -> session overview; every template shows `Action.BACK` and
  the root session list closes the car app via its `OnBackPressedCallback` (PR #154
  behavior).

- Sent message states (#202, 2026-12-27): a user message appears immediately as an
  optimistic bubble with one of four states (`Sending`, `Queued`, `Delivered`, `Failed`).
  The bridge response's user message moves it to `Queued`, the finished reply replaces
  it as delivered, and history reload reconciles by message id (both sides' bridge `id`,
  else `role|time` with user text equality so no-id caches still migrate) so matched
  copies are not duplicated and failed messages the bridge never accepted disappear.
  A retry drops the earlier failed bubble, optimistic text is trimmed to the bridge's
  stored form, `Sending` only matches a message newer than the confirmed history, and
  `loadOlder` reconciles the same way. A failed send keeps its failed marker until
  reload/retry and restores its text through `restoreFailedSend`, merging with any
  newer draft. The car maps the same state-aware list and prefixes user bubbles with
  their state.

- Shared session list controller (#209, 2026-12-27): the car session list moved onto the
  shared `SessionsFlow` in `commonMain` (channel `car`, device `android-auto`, agent
  `general`); `SessionsScreen` contains no reload, generation or mutex logic anymore and
  only renders templates and pushes screens. `SessionsFlow` gained an `agent` parameter
  with default `general`. `CarSessionsState` was reduced to the car-only pending-delete
  projection; `PhoneSessionsState` owns the rest. Shared `SessionsFlowTest` covers the
  car load, create, Add Existing and delete path.

- Car session list paging (#168, 2026-12-26): the car session list keeps the
  `ConversationItem` cards and `New session`/`Add Existing` rows; remaining local
  sessions are reached through a clickable `More sessions` row bounded to
  `SESSION_LIST_MAX_PAGES = 3` (host five-template task quota), with page capacity
  derived from `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)` and bounded
  to `SESSION_LIST_MAX_ITEMS = 6` (fallback 6; the Android Auto DHU reports 1000, which
  would otherwise show every session on one page and skip paging). When sessions remain
  past the bound (for example offline coverage with two
  status rows) the last bounded page ends with a clickable `N more sessions — search` row
  that opens a local `SearchTemplate` over all stored sessions, so no local entry is
  unreachable. Add Existing result rows show title, kind, time and preview, still open
  the voice-first `SearchTemplate` and add+open in one step. The car E2E fake bridge
  serves eight sessions, the driver seeds more than one page of local chats, logs the
  app's `getContentLimit` line, asserts rendered page cards and the More row, checks an
  Add Existing result row and a filtered search row (debug query setting), picks one and
  checks the opened chat request and local-list update, then pages to `sessionsPage=2`
  and asserts no server DELETE.
