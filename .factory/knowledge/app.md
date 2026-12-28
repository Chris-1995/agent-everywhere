# App: modules, car templates, voice, build

Modules (#4):

- `shared`: Kotlin Multiplatform (`commonMain`, `jvmCommonMain`, `androidMain`,
  `desktopMain`): models, bridge HTTP client, session and card state, shared actions.
- `app`: Compose Multiplatform: phone UI.
- `car`: Android library: `CarAppService`, screens, template builders. Depends on `shared`,
  never on Compose. The phone APK packages `app` and `car`.
- `desktop`: Compose Desktop (Kotlin JVM) notebook app over `shared`.

Application ID: `de.hohlbein.agenteverywhere`.

## Shared

- `commonMain`: `Session(id, title, messages, kind)` with `kind: SessionKind`
  (`general`, `decision`, `work`, `factory`; `SessionKind.fromWire` falls back to
  `GENERAL`), `Message(role, text, time)` and `Reply(answer, user, time)`;
  `DecisionCard(title, subtitle, questions, answers, closed)` with
  `DecisionQuestion(id, label, options, recommended)` and
  `DecisionOption(id, label, hint)`; `DecisionPageState` (`Loading`, `Closed`, `Failed`,
  `Open`) maps card/selection/sending transitions and `Open.send` posts each selected
  question in card order (end flag only on the last call for `SEND_AND_END`).
  Bridge capabilities are split into role interfaces in `BridgeClient.kt`:
  `SessionCreateApi` (`createSession(...)`), `ServerSessionsApi`
  (`serverSessions(limit, offset, historyLimit)`), `SessionListApi` (`sessions`,
  `sessionsWithMessages`), `SessionDeleteApi`, `SayApi` (`say`), `AudioSayApi`
  (`sayAudio`), `ChatHistoryApi` (`history`, `historyHash`, `historyUpdate`,
  `historyPage`, `pendingTurn`, `inbox`, `cancelInbox`; only `inbox` and `cancelInbox`
  default to empty/false so older fakes keep compiling),
  `ChatApi`, `DecisionApi`, `CarPageApi`, `SessionTreeApi`, `PageApi`, `ModelApi`,
  `ChannelApi`, and the combined `BridgeClient` for screens sharing one HTTP client.
  `DEFAULT_BRIDGE_URL` is
  `https://opencode-server.tail310833.ts.net:8445`. `sendReply(client, sessionId, text)`
  is the one shared send path used by `ChatState` and the notification reply service
  and takes `SayApi`.
  `PhoneSessionsState` (`sessions`, `loading`, `loadError`, `creating`, `createError`,
  `loaded`, `unreachable`, `pendingDeleteId`) drives the phone list and new-session flow:
  a fresh install or second device starts with an empty list and no automatic creation
  (`startCreate` / `createFailed` / `created` cover the explicit New Session retry;
  `withSession` adds opened, created or Add Existing sessions; `requestDelete` /
  `cancelDelete` / `deleted` remove only the local entry). A failed first load keeps the
  known local list, including an empty list, instead of leaving `sessions` null;
  `commonTest/PhoneSessionsStateTest.kt` covers it.
  `ChatState` (`ChatState.kt`; `historyLimit` defaults to `CHAT_HISTORY_LIMIT = 100`,
  phone and car use that default with `ChatCacheStore`; `recentMessages` keeps the
  latest `CHAT_TURNS = 10` for the car `ConversationItem`) and `DecisionState`
  (`DecisionState.kt`) hold the conversation and decision state shared by phone and car
  renderers: load, waiting/sending, errors, cached messages, merge and hash updates,
  decision answers, and the `unreachable`/`loaded` flags; `ChatState.send` ignores blank
  text but not a running turn: `sending` counts concurrent sends and `waiting` is derived,
  so several prompts can be in flight at once. Load/send drop blank messages while keeping
  all loaded pages. Raw-message history window fixtures shared with the bridge tests are
  in `tests/fixtures/history_window.json`. A sent reply replaces its matching copy in
  place (by bridge id, or by role/time/text when the copy is not part of the pre-send
  baseline), so history order stays stable and repeated turns append separately. `pending` mirrors
  opencode's inbox for the pending list (`refreshInbox`, `cancelPending`). A send made
  while a turn runs elsewhere is also a follow-up, and a steered reply's `inboxId`
  (the opencode user message id, also the inbox item id) matches a cancelled inbox row
  authoritatively; older bridges without it fall back to marking an in-flight follow-up
  by local sequence only when exactly one send matches the trimmed text (audio only when
  it is the sole pending row), ambiguous same-text sends keep their results visible.
  Concurrent sends complete in local
  send order, not HTTP completion order, and a sent user message keeps
  `Message.provisional` (persisted in the chat cache) because a steered response carries
  the inbox arrival time; `HistorySync` matches it to the delivered history message by
  role/text/time and drops the stale cached copy on reopen. `ChatState` tracks which
  send owns `partialAnswer` and `activity`: a completing, failing or cancelled send
  clears only its own preview/activity, so a burst spanning a turn boundary keeps the
  next turn's streamed preview and tool activity; a late preview/activity update from an
  earlier send never overwrites a later send's owner. `sendWithOutcome` and
  `sendAudioWithOutcome` return the assistant message this send actually appended (null
  while its completion is held behind an earlier send, or for cancelled/failed sends);
  `ChatController` and the car live chat notify only for that message, never from
  `messages.lastOrNull()`. Cancelling a follow-up to a turn
  running elsewhere keeps `pendingElsewhere` set so the screen polls on and reloads the
  finished remote turn's history; `refreshPending` re-checks `waiting` after awaiting
  `pendingTurn` and skips the history reload while a send is in flight. `PhoneChatUi.canSend`
  stays off while `state.reloading` so a send cannot race the history merge. The activity box is cleared
  only when no local send and no remote pending turn remain, so a failed send keeps a
  running remote turn visible. Gate waits in `ChatStateTest` are bounded (5 s) and the
  two-send gate test waits for the first callback before starting the second, so a
  failing assertion cannot hang `:shared:testDebugUnitTest`. `PhoneChat.kt` maps that state for the phone
  (`phoneChatUi`, hiding the
  error row when unreachable) and holds `PageOverlayState` for the page overlay host.
  Shared code runs bridge calls on `ioDispatcher`
  (`commonMain` expect / `jvmCommonMain` actual = `Dispatchers.IO`, because commonMain
  has no `Dispatchers.IO`); `kotlinx-coroutines-core:1.9.0` is a shared `commonMain`
  dependency. `bridgeStatus(checking, unreachable)`, `statusTone(kind, status)` and
  `shouldReloadOnVpnReconnect` live in `ConnectionStatus.kt`; shared androidMain has
  `VpnWatcher.kt` (`isVpnConnected(context)`, callback-driven `VpnWatcher`) and
  `StatusIcons.kt` (`statusIconRes(kind, status)`) over the moved `ic_status_*`
  drawables under `shared/src/androidMain/res/drawable/`.
- `jvmCommonMain` (shared by `androidMain` and `desktopMain`): `HttpBridgeClient` with
  `HttpURLConnection` and `org.json` (dependency `org.json:json:20240303`), the
  `Dispatchers.IO` actual, and from #53 the shared Compose UI source set under
  `shared/ui/`; `androidUnitTest` and `desktopTest` also declare `org.json`.
  timeout 5 s connect / 30 s read (including `say`, which the bridge answers promptly),
  calls `GET /sessions?limit=N`, `POST /sessions` with `{"title", "agent"}` plus non-null
  `channel` and `device`, `GET /sessions/<id>/history?limit=N`,
  `POST /sessions/<id>/say` with `{"text": text}` unchanged, `GET /sessions/<id>/card` and
  `POST /sessions/<id>/decision`. `createSession` parses `id`; invalid JSON and a missing or
  blank id throw `BridgeResponseException`, and all non-2xx responses including 404 keep the
  bridge `error` text. `say` parses `answer`, `time` and `user`; when the bridge returns
  202 `pending` with a `turn` id it polls `GET /sessions/<id>/turn?turn=<id>` every 1 s
  until the done response, so short and multi-minute turns share the same `Reply` path
  and `ChatState`/notification-reply callers are unchanged. A transport `IOException`
  during a poll is retried up to 10 times at 1 s intervals so a brief tailnet drop or
  bridge restart resumes the same turn; a non-2xx response still ends the wait at once. A non-2xx
  `error` field becomes the `BridgeResponseException` message (with its HTTP `status`); a 404
  from card or decision returns `null` (closed/missing card), other non-2xx throws
  `BridgeResponseException`; transport failures stay `IOException`. `isBridgeUnreachable()`
  in shared `BridgeClient.kt` treats everything except `BridgeResponseException` as
  unreachable; invalid JSON on any response maps to `BridgeResponseException(200, ...)`.
  `HttpBridgeClient.sessions` parses `id`, `title`, `kind` and `page` and uses
  `GET /sessions?limit=N` only; the phone and desktop `SessionsFlow` load the list first
  for the rows and then request all previews through the single aggregate
  `GET /sessions?limit=N&history=K` (`sessionsWithMessages`), which parses the
  per-session `messages` array and falls back to per-session `history` calls when an
  older bridge answers without any `messages` field (empty list on error).
  `ChannelApi.syncChannel(sessionId, channel)` updates the channel card on
  `ioDispatcher` and ignores failures; phone chat, phone decision and the car chat and
  decision screens call it when they open a session.
- `androidMain` keeps the Android-only pieces: `SessionIcons.kt`, `StatusIcons.kt` and
  `VpnWatcher.kt`.
- Shared unit tests live in `shared/src/commonTest/kotlin/...` and
  `shared/src/androidUnitTest/kotlin/...` with `kotlin("test")` and run in CI as
  `gradle :shared:testDebugUnitTest --no-daemon`; they cover the shared state and
  decision call arguments. `HttpBridgeClientTest` uses a local JDK `HttpServer` and
  the `org.json:json:20240303` test dependency to check `createSession` request bodies,
  id parsing and the error mapping. JUnit 4 rejects `@Test` methods that do not return
  `Unit` (`InvalidTestClassError`); do not write them as expression bodies ending in a
  value-returning call such as `assertFailsWith`.

## Design system (shared, app, car)

- `design/agent-everywhere/` is the design source (`tokens.json` truth; assets SVG).
- `shared/DesignTokens.kt` mirrors every light/dark colour, type style, spacing,
  radius and shadow; `tests/test_project.py` fails on drift against `tokens.json`.
- `shared/src/androidMain/res/drawable/session_*.xml` are the four session icons;
  `SessionIcons.kt` maps `SessionKind -> R.drawable` in one place
  (`SessionKind.iconRes()`). `HttpBridgeClient` reads `kind` with the `GENERAL`
  fallback.
- `app` uses `AgentEverywhereTheme` (light/dark `isSystemInDarkTheme`, Material3
  colour scheme/typography/shapes from the tokens, `AeTheme.colors/type` and
  `DesignTokens` spacing/radii); launcher icon is the adaptive icon in
  `mipmap-anydpi-v26` built from the adaptive SVGs, logos are vector drawables under
  `app/src/main/res/drawable/` (wordmark text outlined for VectorDrawable).
  Material3 `extraLarge` maps to `Radius.Large` (24dp), not `Radius.Full`; full is
  only for status pills and round icon buttons, so Material3 dialog sheets do not
  become stadium shapes that clip inset text.
- `car/CarTheme.kt` converts token colours to day/night `CarColor` and builds
  `CarIcon` from `SessionKind.iconRes()`; session list and chat set the icon. Car
  templates only colour icons/actions, the rest stays with the host.

## Car (Android Auto)

- Manifest: service with action `androidx.car.app.CarAppService` and category
  `androidx.car.app.category.MESSAGING`; `minCarApiLevel` metadata 7 (`ConversationItem`
  needs Car API 7). `automotive_app_desc.xml` declares both `notification` and `template`.
- `Template` lives in `androidx.car.app.model` (the `Screen.onGetTemplate` return type), not
  in `androidx.car.app`.
- `MessageTemplate` is one message with up to two actions, not a chat container.
  Conversations are `ConversationItem`s inside a `ListTemplate` (or `SectionedItemTemplate`).
  `HostValidator` lives in `androidx.car.app.validation`; `createHostValidator()` returns
  `ALLOW_ALL_HOSTS_VALIDATOR` only when the application is debuggable and otherwise allows
  only `androidx.car.app.R.array.hosts_allowlist_sample`.
- Session list: `ListTemplate` with `ConversationItem`s for the sessions in the device-local
  chat list (`filesDir/local-chats.json` via `FileChatListStore`), preceded by selectable
  `New session` and `Add Existing` `Row`s. The page size comes from
  `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)` minus the rows above it
  and the `More sessions` row, bounded to `SESSION_LIST_MAX_ITEMS = 6` (fallback 6 and
  upper bound: the Android Auto DHU reports 1000, which would otherwise put every local
  session on one page and skip paging); `sessionListPage` slices up to
  `SESSION_LIST_MAX_PAGES = 3` pages with
  `More` advancing to the next page (bound stays inside the host's five template steps
  per task). When sessions remain past that bound the last page keeps its trailing slot
  for a `N more sessions — search` row that opens `LocalSessionsScreen`, a voice-friendly
  `SearchTemplate` over all local sessions, so no stored session is unreachable. A fresh
  install starts empty and shows the `New session` and `Add Existing` rows;
  nothing is created automatically. Selecting a session pushes `ChatScreen` (or
  `DecisionScreen` for a decision kind). The session list uses shared `SessionsFlow` with
  `createSession(title = "", channel = "car", device = "android-auto", agent =
  "general")`; a blank title stays blank so opencode names it from the conversation. The
  created session is added to the local list
  and its chat is pushed; returning to the list reloads it so the opencode title appears.
  A creation error shows as a row and keeps the `New session` row usable for a retry.
  The car uses the shared `SessionsFlow`/`PhoneSessionsState`: a failed load keeps the
  loaded list and a fresh install resolves the local list to an empty list, so a failed
  first load shows the known list/error row instead of the loading spinner;
  `buildSessionListTemplate` shows the load error plus a clickable `Retry` row
  (reload) when the bridge is reachable.
- Chat: shared `ChatState` (plain class in `shared/commonMain`) holds `messages`, `waiting`,
  `error`, `loading`, loads `history(session.id, limit = historyLimit)` (default
  `CHAT_HISTORY_LIMIT = 100`, cached older pages kept), and sends through
  `SayApi` on `ioDispatcher`; `ChatScreen` is a thin wrapper that owns a
  `ChatState`, launches on `Dispatchers.Main` and calls `invalidate()` on load
  completion and through the change callback around a send. `send` sets `waiting` and
  calls the callback before `say` (activity row while the turn runs), appends
  `reply.user` plus assistant message with `reply.time` or sets `error`, drops blank
  entries, then clears `waiting` and calls the callback again. `waiting`
  counts own sends and no longer blocks a second reply; the shared state forwards it to
  opencode. Empty history
  and errors still build one `ConversationItem` with placeholder message `No messages yet`
  and the chat callback, so the reply affordance stays available; a history or send error
  adds a `Row` with the error text below it. `buildChatTemplate` in `ChatTemplate.kt` shows
  the latest ten non-blank messages in the `ConversationItem`; sender is `Me` for role
  `user` and `Agent` otherwise (the template truncates at ten). Design: `CarMessaging.kt` holds the shared `selfPerson`,
  `senderNameFor(role)`, `carMessage`, `recentMessages`, `placeholderMessage` and
  `loadingTemplate` used by both car templates. `ConversationItem` keeps the message
  sender as a `Bundle` and `Person` reads it back through `Bundle`; JVM unit tests stub
  `Bundle`, so the sender name is asserted through the pure `senderNameFor`, not through
  `CarMessage.sender`. Shared `shared/src/commonTest/.../ChatStateTest.kt` covers load,
  error, waiting/invalidate order, unchanged say text, a second send while waiting, the answer
  time and the bounded five-message list; `ChatTemplateTest.kt` covers the template
  states and `chatCallback` pass-through.
- Shared send: `SayApi.say(sessionId, text): Reply` (`Reply(answer, user: Message,
  time)`) is `POST /sessions/<id>/say` with `{"text": text}` unchanged; `HttpBridgeClient`
  parses `answer`, `time` and `user`, polls `/sessions/<id>/turn?turn=<id>` on a 202
  `pending` reply, uses the 30 s read timeout and turns a non-2xx `error` field into the
  `IOException` message.
- `ConversationItem` needs a non-empty message list (library `checkState`) and a
  `ConversationCallback`; `Person` needs both name and key (`Me` / `me`).
  `buildSessionListTemplate` takes sessions, `loading`, an optional error text, `status`,
  `creating`, `createError`, `onCreate`, `onAddExisting` and `onSelected`: it shows the
  loading template while loading or creating, offline status rows, an error row for a
  failed load, a creation-error row, the `New session` row, the `Add Existing` row
  (disabled while offline), then `ConversationItem`s for the sessions that fit in the
  six-row budget, a clickable `More sessions` row on earlier pages, and on the last
  bounded page a clickable `N more sessions — search` row when sessions remain.
  A blank title stays empty (also in the chat header and notifications, no `(untitled)`
  placeholder); previews take up to five non-blank messages, otherwise one `No messages
  yet`. Car App `Header` and `Row` builders reject empty titles, so a blank header omits
  its title and the delete confirmation skips the session title row. Every car
  ListTemplate/Message/Pane template sets `Action.BACK` as start header action through
  `statusHeader` (the SearchTemplates set it directly); on the root session list the
  `SessionsScreen` `OnBackPressedCallback` cancels a pending delete or leaves the car app
  with `CarContext.finishCarApp()` because `ScreenManager.pop()` is a no-op at the root.
  `ChatTemplateTest` covers blank headers for loading and loaded chat and
  `SessionListTemplateTest` the blank delete confirmation. Unit test
  `car/src/test/.../CarSessionsStateTest.kt` covers the remaining car-only state
  (resolving the pending delete session from the shared state), and
  `SessionListTemplateTest.kt` covers the row and loading/error states and
  the pure `sessionSelection` index mapping (status rows, creation error, `New session`,
  sessions).
- `SessionsScreen` is a thin Android Auto wrapper over the shared `SessionsFlow`
  (`channel = "car"`, `device = "android-auto"`, `agent = "general"`), configured with the
  car `FileChatListStore`/`FileChatCacheStore` and a main-thread scope cancelled on
  `ON_DESTROY`; it holds no reload, generation or mutex logic and only builds templates
  and pushes screens from the flow callbacks. `CarSessionsState` keeps only the car
  pending-delete projection; list loading, create, Add Existing and local removal state
  come from `PhoneSessionsState`. `ON_START` after the first start reloads the list on
  returning from chat/decision. Unit test
  `car/src/test/.../SessionListTemplateTest.kt` uses JUnit 4 and needs
  `testOptions.unitTests.isReturnDefaultValues = true` for the Android/Car stubs; the
  android workflow runs shared unit tests with `gradle :shared:testDebugUnitTest --no-daemon`
  and car unit tests with `gradle :car:testDebugUnitTest --no-daemon` after
  `:app:assembleDebug`. A local `Remove from list` also removes the session's
  `filesDir/chat-cache/<session>.json` through the shared `FileChatCacheStore`.
- Waiting: the session and decision lists use the loading template while loading; chat
  shows the latest activity row during a turn, then `invalidate()` when answers or
  activity arrive. `ListTemplate.Builder.build()` throws when loading is
  false and the list is empty, so an empty or failed session list shows one hint `Row`.
  `onGetTemplate` uses cached state only; the network runs in a coroutine. No interim text
  messages.
- Voice: the host's reply affordance on `ConversationItem` delivers the recognised text to
  `ConversationCallback.onTextReply(replyText)`. `MessagingStyle` notifications with a reply
  `Action` and `RemoteInput` are required by the category and feed the same shared send.
  Text goes unchanged to the bridge, no second confirmation.
- Car voice recording: `ChatTemplate` shows a voice row (idle/recording/transcribing/retry
  and voice error). While `RECORD_AUDIO` is missing the row reads `Microphone permission
  needed` with the hint `Allow Microphone in Agent Everywhere on your phone` (#245): the
  host may drop `CarContext.requestPermissions` while driving and shows the dialog on the
  phone, so a bare record row looked dead; tapping the hint row still calls
  `requestPermissions`. While the hint row is shown the voice error row is skipped, so a
  denied permission renders one row, not two. `ChatScreen` uses `CarAudioRecord` (`androidx.car.app:app-projected`,
  `RECORD_AUDIO` permission) on a user tap and requests permission via
  `CarContext.requestPermissions`. Recording reads 16 kHz mono 16-bit PCM
  in 512-byte chunks (`CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE`) until the user stops it
  (no pause stop), capped at `CarVoiceRecorder.MAX_AUDIO_BYTES` = 16 MiB (the bridge's
  `AUDIO_MAX_BYTES`); reaching the cap stops capture and shows `Recording too long` without
  keeping the audio. It requests transient-exclusive audio focus (speech/navigation
  attributes) before `startRecording()`, abandons it on stop, destroy and capture end,
  and a focus loss stops capture as `Recording stopped`. `stopAndSend` uploads through
  `ChatState.sendAudio`/`BridgeClient.sayAudio` and shows the answer in the same chat.
  Errors keep the PCM for retry; permission/short-audio/too-long errors discard it. A kept
  recording's error row can discard it, an active voice row is reserved within the
  six-item limit, and a host-closed microphone moves the recorder to an error state.
  `sayAudio` posts to `/sessions/<id>/audio` with a 19-minute read timeout (9 chunks *
  120 s plus the turn); `ChatState.sendAudio` returns `SENT`/`FAILED`/`REFUSED` (refused
  keeps the PCM). `ChatState.send` returns true when the bridge accepted the message or
  the full turn completed, and false when the send was refused locally (blank/not-loaded)
  or the bridge never accepted it, including a 409 that still conflicts after the retry
  loop (up to 21 attempts, each waiting up to `TURN_LOCK_WAIT` 10 s, plus 20 × 0.5 s
  delay: roughly 220 s worst case). A 409 is retried without setting an error row; an
  unaccepted failed send is marked Failed and the phone restores its text into the
  composer only when this send returned false (not when another concurrent send set a
  shared error). A send accepted by the bridge whose poll then fails keeps its Queued
  bubble and returns true, so the composer is not restored. `CarVoiceRecorder` is the
  pure state machine covered by car unit tests.
- Notifications: `CarNotifications.kt` builds a `NotificationCompat.MessagingStyle` for an
  assistant answer with conversation title = session title, a reply action
  (`RemoteInput` key `reply_text`, `SEMANTIC_ACTION_REPLY`, no UI, mutable service
  `PendingIntent`), a mark-as-read action (cancels the notification and, when the card
  carries `EXTRA_ANSWER_FINGERPRINT`, records the answer as handled through
  `AnswerWatcher.markHandled`) and, when
  the session kind is passed, a content `PendingIntent` that launches the app with
  `session_id`, `session_title` and `session_kind`. Channel `messages` (high importance,
  category message) is created by `ensureMessageChannel`, also called from
  `MainActivity`. `ChatScreen` posts after a successful send, `PhoneChatScreen` posts on
  a successful phone send, and `NotificationReplyService` posts the new answer after a
  reply. The reply service is declared in the car manifest (not exported), reads
  `RemoteInput.getResultsFromIntent` and session kind, validates through pure
  `handleNotificationReply` and calls shared `sendReply` on `Dispatchers.IO`.
  `NotificationReplyTest.kt` covers exact text pass-through, ignored empty replies,
  notification callback pass-through, and send/notification failures not escaping.
  `receiveReply` uses `receiveNotificationReply`, which wraps send plus notification
  post in `runCatching`, calls an `onFailure(replyText, error)` hook on failure and
  `stopSelf(startId)` in `finally`. The service posts a failure notification
  (`postReplyFailureNotification`, reply text plus `Not sent: <error>` and the reply
  action) so a failed reply stays visible. `NotificationReplyService.bridgeUrl` is a
  volatile holder; `MainActivity` sets it from the debug `bridge_url` extra (default
  otherwise) so notification replies talk to the fake bridge in debug builds, and an
  `onNewIntent` without `bridge_url` (a notification deep link) leaves the holder
  unchanged. `app` declares
  `POST_NOTIFICATIONS`; `MainActivity` requests it at runtime on API 33+ before showing
  the decision page; `car` depends on `androidx.core:core:1.15.0`.
- Decisions: selecting a `SessionKind.DECISION` session pushes `DecisionScreen`; other
  sessions push `ChatScreen`. Shared `DecisionState` (plain class in `shared/commonMain`)
  loads `client.card(sessionId)` on `ioDispatcher`, treats a `null` card (404 or `closed`) as
  `closed`, posts an option tap immediately with `end = false`, ignores already answered
  questions from `card.answers`, and `sendAndEnd()` posts the current answer with `end = true`
  then marks the card closed. `buildDecisionTemplate` (`DecisionTemplate.kt`) builds a
  `ListTemplate` with header title = card title, a subtitle row, a question-label row per
  unanswered question, option rows with `hint` and the `Recommended` marker in the row text,
  an optional "Send and end" row when an answer exists, and an error row; answered questions
  are filtered out. `DecisionScreen` pops itself on a closed card and calls `SessionsScreen`
  `reload()` so the session list picks up the new kind (a 404 card disappears).
- Connection status (#28): `shared/ConnectionStatus.kt` holds `BridgeStatus`
  (`CONNECTED`, `CHECKING`, `OFFLINE`), `VpnStatus` (`CONNECTED`, `OFFLINE`) and
  `ConnectionStatus` with the labels `Bridge offline` / `VPN offline`, `bridgePulses` for
  `CHECKING`, and `ConnectionStatus.of(bridge, vpnConnected)` where a missing VPN forces
  both offline. `car/CarStatus.kt` builds the header with two icon-only end actions
  (bridge arch, VPN shield; slash drawables offline; `CarTheme` success/warning/danger
  tints; the checking bridge uses the static `ic_status_bridge_checking` glyph with a
  broken deck because the car host renders header action icons statically and never starts
  an `Animatable` drawable, so the amber icon does not pulse on the host; recorded as the
  compromise for #28) and prepends offline status rows to the list, because Android Auto
  header end actions cannot show two labelled indicators; the screen title stays
  untouched.
  Shared `VpnWatcher.kt` (androidMain) checks `NetworkCapabilities.TRANSPORT_VPN` on the
  active network and registers a default network callback; car and phone both use it; the
  car and app manifests declare `ACCESS_NETWORK_STATE`. `SessionsScreen` drops the error row for an
  unreachable bridge: a transport-failed load leaves `sessions` empty with bridge `OFFLINE`,
  the status row shows `Bridge offline`, and `error` stays `null`; a reachable bridge HTTP
  error (`BridgeResponseException`) keeps the bridge `CONNECTED` and passes its message as
  `error` to `buildSessionListTemplate`, which shows that failure row instead of
  `No sessions` (chat/decision keep their error row). A transport-failed creation sets
  `unreachable` and keeps the creation-error row with the list usable. `ChatState` and `DecisionState` track
  `unreachable` (only transport failures from `isBridgeUnreachable()`) and `loaded`; the
  screens derive `BridgeStatus` from those flags, not from any `error`. `VpnWatcher` passes
  the new connected state to its callback; `shouldReloadOnVpnReconnect(connected, loaded,
  unreachable)` (shared `ConnectionStatus.kt`) triggers a retry on VPN reconnect when the
  screen is not loaded or still carries a stale `unreachable` flag from a failed send or
  decision, so the reload clears it (sessions `reload()`, chat/decision `load()`, without
  replaying the failed request); then the screen calls `invalidate()`. Unit tests:
  `shared/ConnectionStatusTest.kt`, `shared/BridgeClientTest.kt`,
  `shared/ChatStateTest.kt`, `shared/DecisionStateTest.kt`, `car/CarStatusTest.kt` cover
  header actions, tints, offline rows, the static checking glyph and the reconnect retry
  rule for connected, checking, bridge-offline and vpn-offline; a plain
  `ContextWrapper` test context lets `IconCompat` build resource icons in JVM tests.

## Phone (Compose Multiplatform)

- Phone session loading (#78): the phone shows rows from `client.sessions(limit = 10)`
  first (#69), then fills all previews with one aggregate `sessionsWithMessages(limit =
  10, historyLimit = 5)` request through `PhoneSessionsState.previewsLoaded`; the car
  still makes the single aggregate request. `previewsLoaded` only updates rows still in
  state, so a late aggregate response cannot drop a session created meanwhile. `SessionsFlow`
  queues a reload requested while the list fetch is in flight and discards stale list or
  preview responses by generation, including a load that predates a successful session
  creation. Bridge preview cache invalidation and staleness rules are in `api.md`.
  The phone `PhoneE2ETest` asserts the list uses `limit=10` followed by
  `limit=10&history=5` and makes no per-session `/history` calls before a chat opens. It
  also has `sessionLoadTiming_comparesLegacySerialWithAggregate`, which measures legacy
  serial vs aggregate cold/warm through the real client and loopback fake bridge (470 ms
  per-history delay) plus UI cold time to first row and all previews, and writes
  `session-load-timings.txt` to the E2E results directory. The session `LazyColumn` carries
  test tag `sessions_list` so that test can scroll to the last preview row; without the
  scroll a ten-row list does not compose its last row on shorter screens.
- Phone run tree (#203): session rows with children (or `children_running > 0`) open
  `AeSessionTreeScreen` instead of the chat via `Session.hasRunTree(localSessions)`
  (`childrenRunning > 0 || childrenCount > 0 || root factory run || any local child`), so a finished server
  run whose children are not in the device-local list still opens its tree; the row shows
  `children_running` next to its kind icon. The tree loads `client.sessionTree(id)`
  (`GET /sessions/<id>/tree`) once for the parent and its server-side children, so
  children that were never opened on this device still appear; `SessionTree` carries the
  parent, children and `depthLimit` (the tree response carries no shell calls). Each
  visible tree row loads its shell calls lazily with `client.sessionToolCalls(id)`
  (`GET /sessions/<id>/tools`, falling back to `sessionDetail(id)`), so the rows show
  before the per-session history fetches finish. The tree shows the parent row, direct
  children indented one level (depth limit is visible in the header) and shell tool
  calls under their session; both row types indent with the `Space4` spacing token per
  level. A blank session title renders no title text and never an `(untitled)` or
  `Session` header placeholder (same phone title rule as the list). Tapping a session
  opens its chat, tapping a tool call
  opens its command/output screen. Phone `ChatListEntry`, `FileChatListStore`,
  `toSessions`/`refreshFrom`, `PhoneSessionsState.previewsLoaded` and `SessionsFlow.open`
  keep the metadata through `SessionMeta` (`meta()`, `applyMeta()`, `mergedFrom()`,
  `mergedFromKeepingCounts()` in `Models.kt`) instead of hand-copied fields; dropping
  them makes the count 0 and the tree empty. `PhoneApp` registers a `BackHandler` for
  the tree: back closes the tool output first, then returns to the session list.
  `FakeBridgeServer` serves `parent_id`/`status`/`children_*` in `/sessions`, plus
  `/sessions/<id>/tree` and `/sessions/<id>/tools`; `PhoneE2ETest.factoryRunTree_…`
  covers the overview count, tap-to-tree, indentation, child metadata/chat, shell
  output and back navigation.
- Phone sessions and new session (#47, #49): `MainActivity` always shows `PhoneApp`;
  a `session_id` extra becomes `initialSession`/`openRequest` (no `session_kind` means
  decision) so `PhoneApp` routes it through `SessionsFlow` like any other open. `PhoneApp` uses
  `SessionsFlow`: it loads `client.sessions(limit = 10)` first and publishes the rows, then
  requests all previews with one aggregate `sessionsWithMessages(limit = 10, historyLimit
  = 5)` call and fills them through `PhoneSessionsState.previewsLoaded` (a failed preview
  request leaves the rows empty, no load error; a reload invalidates earlier preview
  results by generation). With an empty device-local list it shows the `+ New Session`
  row and does not create automatically; the row sits above existing local sessions, and
  selecting a row, the New Session row or a successful creation opens the right screen: a
  decision-kind session opens
  `DecisionPage(sessionId, client, onBack)`, other sessions open the chat. Each row shows
  the title only when it is non-blank (no `(untitled)` placeholder; blank stays an empty
  title, also in the chat header and the shared delete dialog), the kind icon from
  `SessionKind.iconRes()` and `latestMessagePreviewInlines`
  (`PhoneSessionsState.kt`, formatted one-line runs of the newest non-blank message,
  otherwise `No messages yet`).
  Chat history entries carry the assistant `agent` (`Message.agent`) when opencode
  provides it; `messageSenderLabel` labels assistant turns from the session kind
  (`Factory`, `Work`, `Decision`) then the message agent then `Agent`, and the shared
  `AeChatScreen` header shows the session kind icon next to the title.
  Creation errors stay in the list state with a Retry action. After creating, the new
  session is added to the list state with a blank title and opening the chat focuses its
  input; going back reloads the list so the content title comes from opencode (or the
  bridge's first-message fallback). Phone notifications pass the session title through
  without a placeholder. The list reloads on return and by pull-to-refresh
  (`PullToRefreshBox`). The initial load shows only the centered spinner
  (`sessions_loading`) while the header and status stay visible; the `PullToRefreshBox`
  overlay indicator is disabled, and the pull gesture still triggers a reload whose
  `Reloading sessions` row (`sessions_reloading`) shows in the content column. The E2E
  helpers count progress nodes equal to `ProgressBarRangeInfo.Indeterminate`
  (`current = 0f`, `range = 0f..0f`; not `NaN`); the initial-load test asserts exactly one
  indeterminate spinner plus the `Sessions` header and the `VPN offline` status pill (the
  emulator has no VPN transport and the header shows both offline pills), and the pull
  test asserts the `sessions_reloading` row and one indeterminate spinner while its
  `GET /sessions` is in flight and none after. A failed reload keeps the existing rows and shows
  `loadError` with a Retry row above the list (an unreachable bridge sets no error there
  and leaves the status indicator at `Bridge offline`); `createError` uses the same row.
  An empty device-local list still shows the content list with `+ New Session`; a failed
  reload shows `loadError` with a Retry row above it (an unreachable bridge keeps the
  offline status with a Retry action), and a reload in progress shows the
  `Reloading sessions` row. While a create is in flight `Creating session` replaces the
  list. A list reload with
  existing rows disables the `PullToRefreshBox` overlay indicator and shows one
  `Reloading sessions` row (`sessions_reloading`) in the content column between the
  header (`sessions_header`) and the list, so it cannot cover `+ New Session`; the
  `Bridge checking` pill renders its label (not only the pulsing icon) to stay distinct
  from the reload spinner. `DecisionPage` takes an optional `onBack` for the
  in-app decision route (`BackHandler` plus a Back button); with the `session_id` intent
  extra it stays root without a back action.
- Older messages (#141, decisions #112/#114): `ChatState.loadOlder()` calls
  `BridgeClient.historyPage(sessionId, before, limit = CHAT_OLDER_PAGE = 20)`
  (`HttpBridgeClient` requests `/sessions/<id>/history?limit=N&before=<encoded cursor>`
  and parses `messages`/`next`/`has_more`; a response without both `next` and `has_more`
  is an unsupported legacy bridge and returns `null`).
  When the cursor is unknown it walks from the newest page through `next` until
  messages older than the loaded window appear; raw pages can overlap across calls, so
  boundary messages repeated by an older page are dropped before accumulation,
  `splitOlderMessages` finds the longest contiguous overlap and separates the older
  prefix from newer tail messages (the newest page can carry messages newer than the
  loaded window), `mergeOlderMessages` prepends the older prefix oldest-first into the
  latest list (a send or reload finishing in flight is kept) and matches only the page
  tail against the loaded head: assistant text may change at the same role/time while
  existing entries stay authoritative, a same-key user message with another text stays
  a distinct older turn, and blanks are filtered; newer tail messages merge at the end.
  `loadOlder` resets `loadingOlder` in a `finally` so a cancelled car history screen
  (shared `ChatState`) does not leave the load row stuck. `ChatCache` also persists the older cursor
  and exhausted flag, so a reload keeps the cursor and a reopened fully loaded chat stays
  exhausted without walking again. `hasMoreOlder` stays true for a non-cleared loaded chat
  and from a cache with `olderExhausted` false, regardless of how many visible messages a
  raw-limited reset/tail window returned; exhaustion is recorded only when a supported
  older page result has no older messages or no next cursor (or an empty reset clears the
  chat), and an unsupported `null` page leaves `hasMoreOlder` and the cache unexhausted so
  a later bridge upgrade can still page; the start-of-session hint appears once no older
  page remains.
  `PhoneChatUi` carries `hasMoreOlder` and `loadingOlder`; `AeChatScreen` mounts the
  `PullToRefreshBox` only while `hasMoreOlder` is true (so a pull with no older page
  cannot leave the Material indicator stuck), holds a local `pullRefreshing` flag until
  two composition frames after the fetch, keys and markdown control state use stable
  role/time/text occurrence keys so prepending keeps the position and form state, only a
  changed newest message scrolls to item 0, and `Start of session` shows above the oldest
  message. Car `ChatScreen` uses `ChatState` with the shared default
  `CHAT_HISTORY_LIMIT = 100` and the `FileChatCacheStore` under `filesDir/chat-cache`
  (the same cache local removal cleans) so the history screen has loaded pages and cached
  history. The chat `ItemList` is selectable (a `ConversationItem` has no click listener
  and a selectable list cannot mix in row click listeners): index mapping in
  `buildChatTemplate` routes the `ConversationItem`, the `History` row (shown
  whenever the six-item budget allows) and the other action rows; tapping the
  `ConversationItem` opens history regardless; the
  `ConversationItem` still shows the newest ten messages for replying and carries
  `chatCallback` for voice replies, plus a clickable `Load older messages` row that
  becomes disabled while loading. Both open the separate `ChatHistoryScreen` (sharing
  the chat's `ChatState`, with its own VPN watcher) so host back pops to `ChatScreen`
  and from there to the session list; the history screen queries
  `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)` (fallback 6, library cap
  100) and sizes the list so no more than the host limit of rows is sent.
  `buildChatHistoryTemplate` renders newest messages first as plain-text Rows
  (`markdownToPlainText`, sender via `messageSenderLabel`) with a stable-format `Load
  older` row at the top (`Loading older messages…` secondary text and disabled while
  fetching, titles/count unchanged) that calls `ChatState.loadOlder()` through the
  bridge `?before=` cursor when the window reaches the oldest loaded message, or advances
  locally through already loaded older messages without a bridge call, and moves the
  window back one page. Paging is anchored to the oldest displayed message key
  (`HistoryPaging`: `historyMessageKeys` = role/time/text hash plus occurrence counted
  from the oldest side, `historyWindow` takes messages strictly older than the boundary)
  instead of a skip count from the newest end, so a new message arriving at the newest
  end between Load older taps cannot shift the next window into a duplicate, and a
  partial window or a status row changing the slot count keeps the same boundary. The
  screen records the oldest rendered key and `nextOlderStep`/`advanceTo` only move the
  boundary when older messages exist; `historyWindow`/`historyVisibleMessages` and
  `HistoryPaging` are pure and unit-tested. Messages whose `markdownToPlainText` is
  blank are filtered out of the history window instead of rendering raw Markdown.
  `Start of session` replaces the top row once no older page remains; an error is
  attached as secondary text on the top row to keep row titles/count stable, status rows
  count against the same limit, and empty history shows `No messages yet`. `ChatScreen`
  and `ChatHistoryScreen` keep the list visible while `loadingOlder`. `ChatState` has
  `addOnChangeListener`/`removeOnChangeListener` (notified on load start/finish, send
  updates, older-page loading and pending changes); `ChatHistoryScreen` subscribes and
  invalidates on shared-state changes plus removes the listener on destroy, so a reload
  triggered by `ChatScreen` updates an open history screen.
- Phone streamed preview (#106, 2026-12-20): `SayApi.say(sessionId, text, onPartial)` and
  the four-argument activity overload keep callers simple via delegates; `sendReply`
  takes the optional callback.
  `HttpBridgeClient` reports the pending turn's `partial` field from the initial pending
  response and every `/turn` poll, calls `onPartial("")` before retrying a transport error
  (so a reconnect does not leave a stale preview), and leaves the final 200 reply shape
  unchanged. `ChatState.partialAnswer` receives those updates on the caller's coroutine
  dispatcher via a channel while the blocking send runs on `ioDispatcher`; it is cleared on
  success and failure, and never stored in `messages`. `phoneChatMessages` appends it as a
  temporary assistant `Message` with time 0 only while `waiting`, so `AeChatScreen` shows
  the growing text and the final `reply.user` + assistant message with its timestamp
  replaces it without duplication. `ChatStateTest` covers growth, replacement and clearing
  on failure; `HttpBridgeClientTest` covers pending partial parsing and clearing on a
  dropped connection. The test drops one socket and resets the next, because JDK
  `HttpURLConnection` transparently retries a dropped GET once before the client sees the
  `IOException`. `commonTest/ChatControllerTest.kt` covers the waiting state, failed
  send and streaming partial answer (`sendStreamsPartialAnswerBeforeTurnEnds`); the phone
  E2E suite has no streaming test or fake streaming support.
- Phone chat (#46, `PhoneChatScreen.kt`): wraps the shared `ChatState` (history limited to
  `CHAT_TURNS = 10`, oldest first, answer time, blank send ignored in
  both UI and state, a second send while a turn runs accepted) and maps it through shared
  `phoneChatUi` (`PhoneChat.kt`, unit-tested in `PhoneChatUiTest.kt`): an unreachable
  failure suppresses the error row and exposes `bridgeOffline` (which hides the empty
  placeholder); the status indicators (#48) render `Bridge offline` via
  `ConnectionStatus.of`. HTTP errors keep the error row. `canSend` also needs the history loaded, and
  `ChatState.send` ignores a send before `messages` exists so a late history response cannot
  overwrite the turn. `PhoneApp` focuses the composer on open; `BackHandler` returns to the
  list, which reloads. The shared network watcher passed down from `PhoneApp` reuses
  `shouldReloadOnVpnReconnect` to reload history without replaying a failed send. `Session.page` (optional string, parsed
  from the session JSON `page` field by `HttpBridgeClient`, URL or HTML) shows an `Open page`
  row; `PageOverlayState` in shared drives a fullscreen Compose `Dialog` with a `WebView`
  overlay padded by `WindowInsets.safeDrawing`, closing returns to the chat. The composer
  puts a microphone button between the text field and Send: on API 33+ with an available
  on-device recognizer it creates `SpeechRecognizer.createOnDeviceSpeechRecognizer`
  (`ACTION_RECOGNIZE_SPEECH`, runtime `RECORD_AUDIO` permission) and inserts recognised text
  into the input without auto-send; on older APIs there is no on-device recognizer, so the
  button is disabled instead of falling back to cloud speech. `app` manifest adds
  `RECORD_AUDIO`, `ACCESS_NETWORK_STATE` and the `RecognitionService` intent query;
  `ic_mic.xml` is the mic drawable. Screen
  colours, type, spacing and radii come only from `AeTheme` / `DesignTokens`. The bridge
  now emits the session `page` field (latest Lavish URL, plus `pages`) in `GET /sessions`,
  carries `page` on chat message entries with a Lavish URL, and accepts registrations at
  `POST /sessions/<id>/page`.
- Phone Markdown rendering (#68, #135): `shared/PlainText.kt` (`markdownToPlainText`)
  produces plain text (links keep their label, markers drop, fenced code keeps content)
  for notifications; `buildAnswerNotification` applies it so notifications stay plain.
  The shared custom renderer now lives in `shared/MarkdownModel.kt` (parser on
  `org.jetbrains:markdown:0.7.18` with `GFMFlavourDescriptor`) and
  `shared/src/jvmCommonMain/.../ui/AeMarkdown.kt`: headings, paragraphs, nested
  ordered/unordered lists, blockquotes, inline code/emphasis/strikethrough, fenced
  code blocks (language label, copy button, monospace on `surfaceSunken`, horizontal
  scroll), tables with wrapping cells and horizontal scroll, and links. `AeMarkdown`
  renders every chat message in `AeChatScreen` (partial streaming answers use the same
  path because `phoneChatMessages` no longer strips Markdown) and session previews use
  `latestMessagePreviewInlines` with `AeMarkdownInlineText` so previews keep inline
  formatting on one line. The parser decodes leaf escapes and entities, keeps ordinary
  punctuation and unclosed markers literally, keeps unresolved reference-link brackets,
  emits one newline for a hard break, and keeps GFM task-list markers (`[x]` / `[ ]`)
  from the list item's `CHECK_BOX` token in the item's first paragraph. Links open
  `AeLinkChooserDialog` ("Open in browser" / "Open in app"); `PhoneChatScreen` opens
  in-app web links in its existing `PageOverlay` and other links through
  `Intent.ACTION_VIEW`; desktop/other callers fall back to `LocalUriHandler`. The
  failed-send restore still reads a plain draft holder synced on every input change,
  not a `rememberUpdatedState`, because a fast HTTP failure otherwise saw the sent text
  as the draft and duplicated it. The car chat templates stay on raw text. Covered by
  `commonTest/MarkdownModelTest.kt`, `PlainTextTest.kt`,
  `PhoneSessionsStateTest.previewInlinesKeepMarkdownFormatting`,
  `PhoneChatUiTest.chatMessagesKeepMarkdownForTheRenderer`,
  `ChatStateTest.partialAnswerKeepsMarkdownForTheRenderer` and the phone E2E test
  `markdown_rendersFormatted_inPreviewAndChat`, which checks the preview, rendered
  spans, code scroll/copy, wrapping/scrolling table cell and link chooser/page overlay.
- Phone Markdown extras (#137): `MarkdownInline.Image` (URL + alt) renders through
  `AeMarkdownImage` in `AeMarkdownExtras.kt` (http/https/data URIs; bitmap decode is an
  expect/actual `decodeImageBytes` in jvmCommonMain with `BitmapFactory` on Android and
  Skia `Image.makeFromEncoded` on desktop; `.svg` URLs and `data:image/svg+xml` go through
  `parseSvg`, 4 MiB cap, 5 s connect / 10 s read timeout). `MarkdownSvg.kt` parses inline
  SVG into `SvgGraphic` (`viewBox`, shapes, path data, text, inherited fill/stroke/opacity,
  translate/scale/rotate, `currentColor`) and `AeMarkdownSvg.kt` draws it on a Compose Canvas
  using `PathParser`, design tokens and `AeSvgGraphic`; single-line `<svg>` paragraphs that
  the Markdown parser emits as HTML_TAG tokens are also recognized. HTML blocks/fragments
  with radio inputs, text inputs/textarea and buttons become `MarkdownBlock.Interactive`;
  `MarkdownInteractive.kt` parses them and holds `MarkdownControlState` (radio map, text map,
  pressed button) with pure `apply(MarkdownControlEvent)`. `AeInteractiveBlock` renders
  Material3 `RadioButton`, `OutlinedTextField`, `Button`/`OutlinedButton` with `AeTheme` and
  `DesignTokens`, test tags `markdown_radio_*`, `markdown_text_*`, `markdown_button_*`;
  `AeMarkdown` keeps local control state and accepts `controlState`/`onControlEvent`
  overrides (also passed from `AeChatScreen`). Covered by `commonTest/MarkdownExtrasTest.kt`
  (image, SVG, controls parsing and interaction state; `MarkdownModelTest` still passes).
  Follow-up hardening (round 2): HTML/SVG mentions inside Markdown code spans or ordinary
  prose stay literal text; a paragraph containing SVG plus prose splits into text paragraphs
  and SVG blocks (wrapper-only HTML dropped, multiple SVGs preserved); interactive blocks in
  one message get collision-free keys/groups (`b<n>_` prefix on repeats). `AeMarkdown` also
  renders images inside headings, table cells and linked inline content via
  `markdownInlineSegments` (linked images stay clickable). `AeChatScreen` keys LazyColumn
  rows by original message index and hoists `MarkdownControlState` per message
  (`messageControlStateKey` = index, role, time, text hash) so scrolling keeps field values;
  a pressed button sends its label as a chat message when no host `onControlEvent` is set,
  which gives phone and desktop a bridge path without extra wiring.
  Follow-up hardening (round 3): `markdownControlPrompt` builds that button message from
  the message's control state (selected radio labels, non-blank text box values and the
  button label). Standalone radios pair with a following text or a `<label for=...>`
  matching their `id`. SVG transforms are kept as an affine matrix in source order
  (`SvgTransform(a,b,c,d,e,f)`, rotate centre and matrix supported) and applied in
  `AeSvgGraphic`, default fill is `currentColor`, the common CSS named colours resolve,
  and the Canvas clips to its bounds. Data URIs load on `ioDispatcher` with the same
  4 MiB cap as network images; `AeMarkdownImageCache` (screen-level, including failed
  loads, 32 entries) keeps images instant when LazyColumn rows remount.
- Phone connection status (#48): `rememberVpnConnection` in `PhoneStatus.kt` wraps the
  shared `VpnWatcher` and is owned once per `PhoneApp` (passed to sessions, chat and
  decision) and once in a direct `DecisionPage`; updates arrive from the network callback
  without a tap. `AeStatusIndicators` renders `statusIndicators(ConnectionStatus.of(...))`
  shared by phone and desktop: both `status_bridge` and `status_vpn` pills stay visible in
  every state (#74), with labels to the left of the fixed icon pills so the icons do not
  move when the state changes: connected has no label and uses the success tone, bridge
  `CHECKING` shows an amber pulsing pill with `Bridge checking`, offline shows `danger`
  pills with the shared icon and `Bridge offline` / `VPN offline` labels (`statusIconRes`
  and `statusTone` from shared). `PhoneSessionsState` tracks `loaded` and `unreachable`:
  transport load failures leave `loadError` empty and the screen hides `createError`, so the
  status shows `Bridge offline`; HTTP failures keep their error row. `PhoneApp`, `PhoneChatScreen` and
  `DecisionPage` retry a failed load on VPN reconnect through the shared
  `shouldReloadOnVpnReconnect` rule through the one `rememberVpnReconnect` helper,
  clearing stale `unreachable` flags when a retry starts (`startLoad`/`loadStarted`,
  `ChatState.beginLoad`, `DecisionPage.load`) so the status shows checking, without
  replaying a failed send or decision; chat's unreachable send and decision's failed send
  are suppressed in favour of `Bridge offline`. `ChatState.reloading` keeps the checking
  status and loading spinner during a reload. A decision reload merges the user's pending
  `selected` map into `DecisionPageState.loaded(card, selected)` instead of dropping it.
- First slice: the decision page rendered from the card, with "Send" and "Send and end".
  Option hints and the recommended option are shown; the button shows a spinner and is
  disabled while a request is in flight; a closed card (404) shows a short message.
- Phone composer paste (#77, `AeChatScreen.kt`): the composer keeps a `TextFieldValue`
  around the hoisted `String` input (`composerFieldValue` in `AeChatScreen.kt`): text
  and selection from typing/paste are preserved while the hoisted string matches, and
  external changes (send clearing, failed send restore, speech input) move the cursor to
  the end. Unit-tested in `shared/src/desktopTest/.../ComposerFieldValueTest.kt`; the
  instrumented `chat_composer_pastesShortAndLongMultilineText_atCursor` in
  `PhoneE2ETest.kt` waits for the activity window to have focus, sets the clipboard,
  calls `SemanticsActions.PasteText` and checks short/multi-line text, selection via
  `SemanticsProperties.TextSelectionRange` and Send enabled. Android 10+ denies clipboard
  reads without input focus, so `.github/scripts/emulator-e2e.sh` sets
  `hide_error_dialogs 1` and broadcasts `CLOSE_SYSTEM_DIALOGS` to clear the boot-time
  launcher ANR dialog. `launchActivity` itself does not wait for window focus (Compose
  semantics clicks and text input work without it); only the clipboard tests call
  `waitForWindowFocus`, which retries after a `CLOSE_SYSTEM_DIALOGS` broadcast and logs
  `dumpsys window` focus lines before failing, so a stale system dialog does not fail
  every test in the run. The IME's own paste gesture stays a manual emulator/phone check
  in `docs/testing.md`.
- Phone notifications (#52): `PhoneChatScreen` posts the answer notification through the
  shared car helper with the session kind; tapping it launches `MainActivity` with
  `session_id`, `session_title` and `session_kind`, which opens
  `PhoneApp(initialSession = ...)` directly in the chat or decision screen, and
  `onNewIntent` updates an already running activity. A `session_id` without kind opens
  through `PhoneApp` as a decision session, so it is added to the local list like any
  other open. Notification replies use the same `NotificationReplyService` and
  `sendReply` path as the car, and mark-as-read cancels the notification and records the
  answer fingerprint, so the background watch does not repeat the card.
- Phone notifications (#52, #200): the answer card is the shared car notification
  (`postAnswerNotification`): `MessagingStyle` with the full answer as plain text and
  the session title, reply (`RemoteInput`) and mark-as-read actions, and
  `VISIBILITY_PUBLIC` so the text stays readable on the lock screen. One notification
  id per session, so a second answer updates the same card instead of stacking; every
  answer re-alerts (no `FLAG_ONLY_ALERT_ONCE`) on the high-importance `messages`
  channel. Tapping it launches `MainActivity` with `session_id`, `session_title` and
  `session_kind`, which opens `PhoneApp(initialSession = ...)` directly in the chat or
  decision screen, and `onNewIntent` updates an already running activity. A
  `session_id` without kind opens through `PhoneApp` as a decision session, so it is
  added to the local list like any other open. Notification replies use the same
  `NotificationReplyService` and `sendReply` path as the car, and mark-as-read cancels
  the notification. `VisibleChat` (car `CarNotifications.kt`) holds the resumed chat
  session: `postAnswerNotification` skips it, and `SessionPresence` in `PhoneApp`
  cancels the card when a session opens (chat or decision) and clears the gate on
  pause; `MainActivity.applyIntent` cancels on a session intent too. The phone chat no
  longer posts a card for its own answers.

- Phone local removal (#83, #113, #116): the pull-to-refresh overlay indicator is
  disabled (#71) and reloads show the content `Reloading sessions` row. Each row overflow
  opens `Remove from list` (test tag `session_remove_<id>`); confirming
  `AeDeleteSessionDialog` removes only the device-local entry and its chat cache, never
  the server session and no DELETE request. Covered by the phone E2E remove-from-list
  and reload tests plus a fast pull.
- `DecisionPage(sessionId, HttpBridgeClient())` loads the card on `Dispatchers.IO` via
  `BridgeClient.card`, renders `title`, `subtitle`, each question label and option
  label/hint, marks the option whose id equals `question.recommended` with `Recommended`,
  and prefills selections from `card.answers`. Selection is disabled while sending. Both
  buttons are disabled during a request and the active one shows a
  `CircularProgressIndicator`; `send` posts the selected answers with `end = false` for
  "Send" (stays open, updates card/answers) and `end = true` on the last answer for
  "Send and end" (maps to `Closed("Decision sent")`). A 404 from card or a decision maps
  to `Closed`, other failures to `Failed("Could not load the card")` or `Open.error`.
  `app` declares `kotlinx-coroutines-android:1.9.0` directly.

- App version (#184): `AppVersionInfo(versionCode: Int?, versionName, buildDate)` in
  `shared/commonMain/AppVersionInfo.kt` formats `versionLine` as
  `<versionCode> · built <yyyy-MM-dd>`, or `built <yyyy-MM-dd>` when `versionCode` is null
  (both covered by `AppVersionInfoTest`). `AeSessionsScreen` takes `versionInfo` and shows
  a quiet `About` entry below the last session row (`sessions_about`); `AeAboutDialog`
  shows the line, `versionName` and copies the exact line to the clipboard via
  `LocalClipboardManager` (tags `about_dialog`, `about_version`, `about_close`, E2E
  `aboutDialog_showsVersionAndCopiesTheLine`). `appVersionName` in `gradle.properties` is
  the single source for the version name read by both `app` and `desktop`. Phone builds
  the values from `BuildConfig.VERSION_CODE`/`VERSION_NAME` and `BUILD_DATE`, generated in
  `app/build.gradle.kts` (`buildConfig = true`, `LocalDate.now(ZoneOffset.UTC)`); desktop
  gets `desktopVersionInfo` (`versionCode = null`) from the `generateBuildInfo` task in
  `desktop/build.gradle.kts`, which declares `buildDate` and `appVersionName` as task
  inputs so a new date reruns it. In Gradle Kotlin DSL `java.time.LocalDate` does not
  resolve (`java` is the Java extension); import `java.time.LocalDate`/`ZoneOffset` at
  the top of the script.

## Session delete (#51; local-list switch #113, #116)

- `BridgeClient.deleteSession(sessionId): Boolean` / `HttpBridgeClient` still map
  `DELETE /sessions/<id>` (2xx true, 404 false, other non-2xx `BridgeResponseException`,
  transport failures `IOException`), but no app flow or screen calls it: server sessions
  are never deleted from the app.
- Phone: `PhoneSessionsState` holds only `pendingDeleteId` (`requestDelete`,
  `cancelDelete`, `deleted`). Each session row has an overflow icon button
  (`AeIcons.Overflow`, muted, test tag `session_menu_<id>`) that opens a `DropdownMenu`
  with `Remove from list` (test tag `session_remove_<id>`); tapping it opens
  `AeDeleteSessionDialog` in `AeDeleteDialog.kt` (test tag `delete_dialog`) asking
  `Remove from list?` with Cancel/Remove (#70, #82). It is a `BasicAlertDialog` around its
  own `Surface`, styled from `AeDeleteDialogStyle`: `Radius.Large` shape, `surfaceRaised`
  container, no tonal elevation, `Space4` horizontal window inset and `widthIn(max =
  480.dp)`, `Space6` content padding, title/body in the title/body type styles and
  `ink`/`inkMuted`, and one full-width action row with `OutlinedButton` Cancel (test tag
  `delete_cancel`) and a `dangerSoft`/`danger` Button Remove (test tag `delete_confirm`)
  at `Space3` gap. Title and body carry tags `delete_title` and `delete_body`. Confirming
  calls `removeFromList`: only the local entry and the session's chat cache are removed,
  and the reload/refresh cannot bring the row back because `SessionsFlow` serialises list
  read-modify-save and bumps its list generation on remove.
- Car: each `ConversationItem` gets one `Remove` action (trash icon `ic_delete`, danger
  tint) that opens `buildDeleteConfirmationTemplate` (`Remove from list?` header, optional
  session title row, status rows, `Remove` / `Cancel` rows). `CarSessionsState.of` derives
  the confirmation's `pendingDelete` session from the shared `pendingDeleteId`;
  `SessionsFlow.confirmDelete` removes the row locally, persists `withoutSession` and
  removes the chat cache. There is no delete loading template, no delete error state and
  no client delete call.

## Desktop (Compose Desktop)

- `desktop` is a Kotlin JVM module with `org.jetbrains.compose` and `kotlin("jvm")`
  (Compose Desktop 1.7.3, main class `de.hohlbein.agenteverywhere.desktop.MainKt`,
  window 1040x760). It depends on `shared`; no state, client or screen logic is forked.
  `shared` exposes the JVM target as `jvm("desktop")`, and app/desktop share the JVM
  bridge client through `jvmCommonMain`.
- Shared Compose source set (`shared/src/jvmCommonMain/kotlin/de/hohlbein/agenteverywhere/
  shared/ui/`, Compose deps only in `jvmCommonMain`) holds the neutral screens both
  renderers call: `AgentEverywhereTheme` / `AeTheme` / `aeShapes`, `AeIcons`,
  `AeStatusIndicators`, `AeSessionsScreen`, `AeDeleteSessionDialog` /
  `AeDeleteDialogStyle`, `AeChatScreen`, `AeDecisionPage`, `AePrimaryButton`,
  `AeCenteredMessage`, `AeErrorRow`, `rememberReconnect` and `formatTime`. `app` and
  `desktop` keep only platform wrappers: Android speech/mic, WebView page overlay,
  notifications, `VpnWatcher`/`rememberVpnConnection` and `BackHandler` stay in `app`;
  `desktop` passes `vpnConnected = true`. The shared screens use the shared design
  tokens, session/status vector icons and chat/decision state.
- Shared flows in `commonMain`: `SessionsFlow` owns the device-local list load (server
  list then aggregate previews, generations discarding stale responses, queued reloads
  and mutations serialised on `ioDispatcher` under a `Mutex`), explicit create
  (channel/device/agent) and local removal confirmation for phone, desktop and car;
  `DecisionPageFlow` owns card load, selection and send, including reachability and
  failed-send recovery. `SessionsFlowTest` and `DecisionPageFlowTest` in `commonTest`
  cover all three paths, including fresh installs, local add/remove, metadata cache,
  sessions visible before gated histories finish and failed histories.
- The desktop app has the device-local session list (new session, preview, kind icon,
  reload, Remove from list confirmation), chat (history, send, waiting spinner, errors,
  ready to retry a failed send), decision page (questions, options, hints, recommended
  marker, Send and Send and end), bridge status indicators and a settings screen. No
  speech pipeline yet (mic/camera/gestures later, `notebook` channel).
- Settings: bridge URL and channel (`notebook` default, `phone`, `car`) persist to
  `$XDG_CONFIG_HOME/agent-everywhere/desktop.properties` (fallback
  `~/.config/agent-everywhere/desktop.properties`); blank URL, a URL without an
  `http`/`https` scheme and host (for example `https://`) and unknown channel fall
  back to defaults. `DesktopSettingsStore.save` returns `Result<Unit>`; the settings
  screen shows `saveError` and stays open when saving fails. `createSession` gets the chosen channel and `device = "desktop"`,
  and opening a session calls `ChannelApi.setChannel` (`POST /sessions/<id>/channel`).
  The bridge preserves a stored
  `device` and `feature` when a channel update omits those keys (`bridge.py`
  `set_channel`), so reopening a session does not clear them. Saving a new bridge URL
  recreates the client and reloads.
- Desktop has no Android VPN transport, so it calls `ConnectionStatus.of(..., true)`
  and shows bridge `Bridge offline` / `Bridge checking` pills. `AeIcons` reuses the
  same vector path data as the Android session and status drawables.
- `DesktopSettingsTest` covers defaults, save/load round trip, URL validation and
  normalization. CI step `gradle :desktop:build :shared:desktopTest --no-daemon` builds
  desktop and runs shared common tests on the JVM target.

## Build and test

- The Pi cannot build Android; GitHub Actions does (#6). Workflow
  `.github/workflows/android.yml` job `debug` runs Gradle 8.9 on JDK 17 with
  `gradle :app:assembleDebug` (plugins: Kotlin 2.1.0, AGP 8.7.2, Compose Multiplatform
  1.7.3, `androidx.car.app:app:1.7.0`). The same workflow builds desktop with
  `gradle :desktop:build :shared:desktopTest --no-daemon`. No Gradle wrapper in the repo;
  CI installs Gradle through `gradle/actions/setup-gradle@v4`. Locally on the Pi no
  Android or desktop Gradle build is possible.
- Phone E2E: `app/src/androidTest/.../PhoneE2ETest.kt` drives the real `MainActivity`,
  `HttpBridgeClient` and the shared `Ae*` Compose screens against loopback
  `FakeBridgeServer` (sessions, history, create, say, card, decision, delete, channel). Debug
  builds accept `MainActivity.EXTRA_BRIDGE_URL` (`bridge_url`) and
  `app/src/debug/AndroidManifest.xml` allows local cleartext; release ignores the extra.
  Debug builds also accept `MainActivity.EXTRA_VPN_CONNECTED` (`vpn_connected`) to pin
  the VPN status in E2E status-pill checks; it reaches sessions, chat and decision
  (including a direct `session_id` decision page).
  Test tags on the shared `AeSessionsScreen`, `AeChatScreen` and `AeDecisionPage` cover
  `sessions_list`, session rows, `session_menu_<id>`, `session_remove_<id>` and local
  removal confirmation (`delete_dialog`, `delete_title`, `delete_body`, `delete_cancel`,
  `delete_confirm`), status icons
  (`status_bridge`, `status_vpn`), chat input/send/back and decision options/buttons.
  The E2E tests cover list/chat/reply, initial load showing one indeterminate spinner
  with the header and `VPN offline` status pill visible (with a `sessionListGate` on
  `FakeBridgeServer` delaying `GET /sessions`), a pull-to-refresh gesture showing the
  `sessions_reloading` row while its `GET /sessions` is in flight, composer short and
  long multi-line paste with cursor placement, markdown preview/chat,
  five sends in flight during a turn with the pending list (edit, cancel, kept
  across reopen; `sayGate` on `FakeBridgeServer`; leaving the chat cancels its
  screen-scoped send jobs, so the Delivered transition is asserted before navigating
  away while `keepInboxAfterSay` keeps the inbox rows), decision selection/end, remove-from-list cancel/confirm (server session kept,
  no DELETE request), the remove dialog at 1.5x accessibility font scale, the content
  reload row after removal (gated list latch and fast pull), empty-list creation,
  list error/retry,
  reload indicator bounds and status-pill separation (exactly one progress node between
  header and `+ New Session`), bridge offline without a reload indicator, a gated
  history that keeps the header and rows visible before previews arrive,
  notification/deep-link intents, the serial/aggregate load timing comparison, connected
  status screenshots on list/chat/decision, chat cache reopen with hash comparison and a
  long cached chat reopened at its newest message (`chatReopensFromCache_...` and
  `cachedLongChat_reopensAtNewestMessage_...`), and checking/offline status checks on
  chat/decision with unchanged icon bounds (`historyGate` and `cardGate` on
  `FakeBridgeServer`). The dialog
  checks assert the `AeDeleteDialogStyle` shape and spacing tokens (`Space6` padding,
  `Space4` inset, `Space3` button gap) and `aeShapes().extraLarge` directly, measure
  title/body/action bounds against the tagged Surface using values derived from
  `DesignTokens`, and check the text layout contains every character inside its node with
  no visual overflow; the large-font test sets `settings put system font_scale 1.5`
  through shell, reads the value back to confirm the write, and reports a failed restore
  as a test failure. Tests launch the real activity with `ActivityScenario`,
  deliver later intents through activity-task flags, and capture screenshots with shell
  `screencap` under `/data/local/tmp/agenteverywhere-e2e`. Activity starts and
  `onNewIntent` briefly detach the Compose hierarchy, so wait helpers swallow Compose's
  `No compose hierarchies found` exception and retry until timeout. On the slow
  software-rendered emulator the new input text can arrive one composition after
  `performTextInput`, so send clicks first call `waitUntilTagEnabled("chat_send")` (an
  earlier click on the still-disabled node is a silent no-op). Two more E2E timings:
  focusing opens the keyboard and the composer moves above it only once the IME inset
  reaches Compose, so `clickChatSend` waits until the send button sits in the upper 75 %
  of the root and has held still before tapping (a tap at the old bottom position lands
  on the keyboard or gesture bar and the message is never sent); and each answer posts a
  high-importance notification whose heads-up pins for about 5.7 s, whose unpin makes
  SystemUI hide the IME, so `PhoneE2ETest` cancels all notifications in `setUp` and
  `tearDown` to keep that out of the next test. Workflow job `emulator-e2e`
  depends on `debug`,
  boots Pixel 6 API 35 on KVM and runs `gradle :app:connectedDebugAndroidTest --no-daemon`;
  it uploads screenshots, XML, reports and logcat as artifact `phone-e2e-results` and both
  APKs as `phone-e2e-apks` even on failure. Both jobs sign with the fixed keystore when
  secrets exist; `android.injected.testOnly=false` lets the test APK install over ADB on
  MIUI. It is a required check on `main`. Fixed after the 2026-12-19 Poco pass:
  safe-drawing/status-bar insets, keyboard resize instead of pan, and transparent themed
  system bars. The list findings from #69, #70 and #71 are fixed.
- Checks: no Gradle or Android SDK on the Pi, so Kotlin code and Compose UI are verified by
  the CI workflow (compile plus shared/car unit tests) and not locally; only Python checks
  run on the Pi.
- Signing: fixed keystore lives at `/mnt/oc-storage/keystore/android.jks` (password in
  `/mnt/oc-storage/keystore/password`; neither in git nor served), base64 in secret
  `ANDROID_KEYSTORE_BASE64`, plus `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
  `ANDROID_KEY_PASSWORD`. All four secrets are set in the repository. The workflow requires
  them on push to `main` and manual runs; pull requests (forks and Dependabot included)
  without secrets skip fixed signing and use Android's debug key.
  `app/build.gradle.kts` reads them via env `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`,
  `KEY_ALIAS`, `KEY_PASSWORD` and uses signing config `fixed` for both debug and release;
  without the env vars it falls back to local debug signing.
- Delivery: workflow artifact `agent-everywhere-debug` contains `app-debug.apk`. Pi:
  `gh run download --repo Chris-1995/agent-everywhere --name agent-everywhere-debug --dir
  ~/agent-everywhere-apk`; `adb` is installed on the Pi (apt package `adb`); with the phone
  on Pi USB, `adb install -r ~/agent-everywhere-apk/app-debug.apk`. HTTPS in the tailnet:
  copy to `/mnt/oc-storage/agent-everywhere/agent-everywhere.apk`, served by
  `tailscale serve --https=8446` at
  `https://opencode-server.tail310833.ts.net:8446/agent-everywhere.apk`; the route is in
  `bin/download-link`. Status 2026-12-18: keystore, secrets, `adb`, the 8446 serve and the
  route are in place; the workflow has not yet run (branch not pushed) and no phone was
  attached, so signed APK and install over USB are unverified.
- Android Auto launcher gate (2026-12-20): sideloaded Car App Library apps
  (`template`/`MESSAGING`) are denied by the Android Auto validator on a normal head unit
  whatever "Unknown sources" is set to (Google: the option doesn't apply to Car App Library
  apps). The car launcher icon needs an install through the Play internal testing track or
  a developer head unit (AAWireless developer mode / Desktop Head Unit); the manifest and
  APK are already correct.
- Play internal testing build (2026-12-20): `targetSdk` and `compileSdk` 36 for all Android
  modules, AGP 8.9.3 with Gradle 8.11.1. The workflow builds `:app:bundleRelease` signed
  with the fixed keystore and uploads artifact `agent-everywhere-release`
  (`app/build/outputs/bundle/release/*.aab`); `versionCode` is
  `github.run_number * 1000 + github.run_attempt`. Console steps (personal Play account,
  app, Android Auto form factor, Play App Signing, internal testing email list, opt-in
  link, install from Play Store) are in `docs/operations.md`.
- Gradle config notes: app manifest uses built-in theme, no launcher icon resources; car
  library manifest merges the `CarAppService`, category MESSAGING, application meta-data
  `androidx.car.app.minCarApiLevel=7` and `res/xml/automotive_app_desc.xml` into the
  phone APK. `minCarApiLevel` must be `<application>` meta-data, not `<service>`
  meta-data: otherwise `CarAppService.getAppInfo()` throws
  `IllegalArgumentException: Min API level not declared in manifest` when Android Auto
  binds and the host shows "unexpected error" (fixed 2026-12-21, issue #130).
- Android Auto emulator job (`car-e2e`, 2026-12-21): `.github/workflows/android-auto.yml` is a separate workflow with
  `build-debug-apk` and `car-e2e` on Pixel 6 API 35 `google_apis_playstore` x86_64. It downloads
  the pinned Android Auto 18.2.6646 `x86_64` bundle from APKMirror at runtime
  (`.github/scripts/car-fetch-android-auto.sh`, `apkmirror-dl` pinned commit), installs
  `extras;google;auto` plus `libc++1`/`libc++abi1`, and runs
  `.github/scripts/android_auto_e2e.py`. The driver uses `uiautomator dump` to enable
  Android Auto developer mode (Version x10), Unknown sources, Start head unit server and
  the notification listener, connects the headless DHU under Xvfb with SDL software
  rendering (`desktop-head-unit --headless`) through `adb forward tcp:5277 tcp:5277`,
  accepts first-connect onboarding on the emulator screen, opens the Android Auto app
  grid, taps Agent Everywhere (pinned Android Auto 18.2, 720p DHU layout) and asserts
  that the car screen requests `GET /sessions?limit=10&history=5` from the fake bridge.
  It uploads DHU screenshots plus logcat/UI dumps as `car-e2e-results`. Before installing
  packages the driver disables the Play Store (`pm disable-user --user 0 com.android.vending`,
  `settings put global auto_update_apps 0`): on the Play image a Play services auto-update
  a couple of minutes after boot kills the gearhead projection process, after which the
  DHU TLS handshake never completes (seen in #168 round 4). Debug
  builds read the global setting `ae_debug_bridge_url` (`DebugBridge.kt`,
  `shared/src/androidMain`); the car `SessionsScreen` uses it only when debuggable and
  release keeps `DEFAULT_BRIDGE_URL`. The job points it at `http://127.0.0.1:8765`,
  sets `ae_debug_vpn_connected=1` so the no-VPN emulator shows connected status and
  enables Add Existing (`VpnWatcher.connected` and `isVpnConnected` both go through
  `debugVpnConnected(context)`, which reads `ae_debug_vpn_connected` via the
  `debugSettingReader` test seam; `VpnWatcherTest` covers connected and offline),
  starts `.github/scripts/car-fake-bridge.py` on the host and uses `adb reverse
  tcp:8765 tcp:8765`. The APKMirror download is third-party and not cached in the repo;
  the Android Auto version is pinned; onboarding terms are accepted only on the
  throwaway emulator. Accepting the first-connect onboarding restarts Android Auto and
  can drop the DHU connection; the driver checks the DHU process after onboarding and
  reconnects (restarting the head unit server if needed). DHU writes and screenshots
  raise a clear `DHU connection lost` / `DHU exited` error instead of a broken pipe.
  The emulator action runs with `disable-animations: false`: its animation setup calls
  `adb shell settings put` right after boot and an `error: closed` there failed the job
  while the emulator was still alive (`adb emu kill` succeeded); `android_auto_e2e.py`
  `wait_boot` already sets the three animation scales to 0 and tolerates an adb hiccup.
  Known intermittent failure (2026-12-23): the DHU TLS handshake could fail on every
  attempt while `GH.DHUService` logs `Network server running on port 5277`; the same
  commit passed the android-auto workflow 30 minutes earlier and `main` showed the same
  flake. Cause found in #168 round 28: the job used `adb emu redir add
  tcp:5277:5277`, and QEMU's console redirect occasionally accepted the DHU's TCP
  connect on the host without ever delivering it to the guest listener, so the DHU sat
  before the ServerHello until its 45 s timeout on every attempt. The driver now uses
  `adb forward tcp:5277 tcp:5277` (through adbd to the device's listener, same as the
  manual DHU steps), removes any leftover console redirect first (`ensure_head_unit_forward`)
  and re-asserts the forward before each DHU attempt.
- Desktop Head Unit runs on the developer's computer, not the Pi (aarch64, no Android
  Studio): SDK package `extras;google;auto`, Android Auto app on the phone (updated, signed
  in), Android Auto developer mode (tap Version 10 times), Start head unit server, USB
  debugging, `adb forward tcp:5277 tcp:5277`, then
  `$ANDROID_SDK/extras/google/auto/desktop-head-unit`. On Linux add `libc++1`, `libc++abi1`
  and glibc 2.32 or later.

## Bridge audit changes (#73)

- `GET /sessions` looks up blank-title histories for the title fallback in a parallel
  pool (up to 5 workers) instead of one sequential loop; the response keeps the
  `id`/`title`/`agent`/`kind`/`updated`/`channel` fields and the phone/desktop list still
  loads previews per row through `history`. The phone E2E `FakeBridgeServer` has a
  channel branch that records and returns `POST /sessions/<id>/channel`; the phone E2E
  test asserts the channel POST when a chat opens.
- `HttpBridgeClient` wraps every JSON parse (`sessions`, `history`, `say`, `card`,
  `decision`, `createSession`) in `BridgeResponseException(200, ...)`, so broken or
  truncated JSON is a bad response rather than `Bridge offline`.
- Phone chat/decision and car chat/decision call the shared suspend `syncChannel`
  (`BridgeClient.kt`, ignores errors) on open: `"phone"` from app screens, `"car"` from
  car screens. Desktop continues to call `setChannel` itself.
- The shared `PhoneSessionsState` used by the car keeps the previous list on a failed
  reload and sets a failed first load to an empty list (no permanent spinner);
  `buildSessionListTemplate` takes `onRetry` and renders an error row plus a clickable
  `Retry` row when a reload fails (suppressed while the bridge status already shows
  offline).
- Notification replies: `receiveNotificationReply` takes an `onFailure(replyText, error)`
  callback; `NotificationReplyService` posts a `MessagingStyle` failure notification
  (`buildReplyFailureNotification` / `postReplyFailureNotification`) showing the unsent
  text and error with the reply action still available. `NotificationReplyService.bridgeUrl`
  is a volatile companion holder that `MainActivity` sets from the debug `bridge_url`
  extra and leaves unchanged on an `onNewIntent` without it; debug notification replies
  therefore hit the fake bridge.
- `DesktopSettingsStore.save` returns `Result<Unit>`; `DesktopSettingsScreen` shows
  `saveError` and `DesktopApp` keeps the settings screen open on failure.
- README state table no longer lists car notifications, decision list and status as in
  progress.

## Device-local chat list (#136, 2026-12-22)

- `shared/commonMain/ChatList.kt` holds `ChatListEntry(sessionId, title, preview, time,
  kind, page)` and `ChatListStore` (`load`/`save`), plus `InMemoryChatListStore` and pure
  helpers (`Session.toChatListEntry`, `ChatListEntry.toSession`, `withSession`,
  `withoutSession`, `refreshFrom`, `toSessions`). One entry stores only list metadata and
  the last preview/time; the server session stays the source of truth for the conversation.
- `shared/jvmCommonMain/FileChatListStore.kt` stores one JSON file (`{"entries":[...]}`)
  atomically; missing or corrupt files load as an empty list (fresh install starts empty).
  The atomic write is the shared `writeJsonAtomically` (`JsonFiles.kt`), used by all four
  JSON file stores (`FileChatListStore`, `FileChatCacheStore`, `FileModelRecentsStore`,
  `FileAnswerSeenStore`).
  Phone uses `filesDir/local-chats.json`, car `filesDir/local-chats.json`, desktop
  `$XDG_DATA_HOME/agent-everywhere/local-chats.json` (`defaultDesktopChatListFile`).
- `SessionsFlow` takes `localList: ChatListStore`; `load()` fetches the server list and
  shows only sessions whose ids are in the local list (local entries missing from the
  server list keep their cached metadata), refreshes cached title/preview/time from list
  and preview responses, and on a failed load falls back to the cached local list
  (including an empty list, so a fresh install/offline still shows New Session plus the
  offline status/Retry action). `open(session)` and `addExisting(session)` add a session
  and open it in one step; `create()` adds the new session; `removeFromList(sessionId)`
  and `requestDelete`/`confirmDelete` remove only the local entry (and its chat cache)
  and never call `BridgeClient.deleteSession`. Every local read-modify-save runs on
  `ioDispatcher` under a `Mutex` and bumps a list generation; in-flight list fetches and
  mutations are serialised so open/create/remove cannot be overwritten, and previews
  merge into the current store (a late response keeps newly added rows). A fresh load
  with an unreachable bridge still keeps the known local list (empty on a fresh install)
  and the screen shows New Session plus Retry; a cached page URL is kept when an update
  has none. No automatic create on an empty list. `ChatListEntry.updatedFrom`,
  `PhoneSessionsState.withSession` and `previewsLoaded` keep a cached page URL when an
  update has none.
- Phone/desktop `AeSessionsScreen` keeps the overflow action as `Remove from list`
  (tag `session_remove_<id>`) with a local-removal confirmation dialog (`Remove from
  list?`, button `Remove`); the app never calls the server-delete path. Car uses the
  same store and shared `SessionsFlow`, keeps local deletion (no server delete) and
  shows a New session row on an empty loaded list; the shared flow serialises list
  read-modify-save and generation checks for all three UIs. A legacy `session_id`-only
  deep link (no `session_kind`) opens through `PhoneApp` as a decision session instead of
  bypassing `SessionsFlow`, so it also adds the session to the local list. Phone E2E seeds
  `local-chats.json` from the fake server for list tests (`seedLocalListFromServer`) and
  covers remove-from-list leaving the server session alive.
- Tests: `commonTest/ChatListTest.kt`, `commonTest/SessionsFlowTest.kt` (fresh install,
  auto-add, Add Existing, remove, local delete, metadata offline), `commonTest/
  PhoneSessionsStateTest.kt`, `desktopTest/FileChatListStoreTest.kt` (fresh install,
  round trip, corrupt fallback), car state/template tests.

## Phone/desktop model picker (#138, 2026-12-22)

- `Models.kt` adds `ModelInfo(id, providerID, name, variants, enabled)` and
  `ModelRef(id, providerID, variant)`; `ModelApi` declares `models()`,
  `sessionModel(sessionId)` and `switchModel(sessionId, model)`; `HttpBridgeClient` calls
  `GET /models`, `GET /sessions/<id>/model` and `POST /sessions/<id>/model`
  (`{"model":{"id","providerID","variant"}}`, omitting `variant` for `"default"`).
- `ModelPicker.kt` (commonMain) holds the pure helpers `groupModels` (enabled only, search
  by name/id/provider, grouped by provider), `recentModelEntries` (max 5,
  `withRecentModel`), `modelProviderLabel`, `modelChipLabel`, `ModelPickerState` and
  `ModelPickerFlow` (parallel load of current model + catalog, switch current session,
  switch error/unreachable states). Recents persist in `FileModelRecentsStore`
  (`model-recents.json` in phone `filesDir` and desktop data dir) via `ModelRecentsStore`.
- `AeModelPicker.kt` (jvmCommonMain) puts the compact model chip above the composer
  (`model_chip`) with a `BasicAlertDialog` selector overlay (`model_picker`): search field
  at top (`model_search`), recent section, provider groups in a scrollable `LazyColumn`,
  current marker (`Current`), inline variant chips with a `Default` choice first, loading,
  error/retry and switching states. The chip disables while bridge/VPN is offline; only the
  current session is switched, new sessions keep the server default. Android Auto stays a
  separate issue.
- Tests: `commonTest/ModelPickerTest.kt` (state, search/grouping, recents, request refs),
  `androidUnitTest/HttpBridgeClientTest.kt` (models JSON, session model GET, switch POST
  body/error) and `desktopTest/FileModelRecentsStoreTest.kt`.

## Background activity box (#139, 2026-12-22)

- `Activity.kt` (commonMain) holds `ToolActivity(tool, label, status, input)` with a
  readable `title` fallback matching the bridge labels, `shortActivityInput` (at most
  three lines and 80 characters per line), `ActivityState` (`None`, `Thinking`, `Running`)
  and the one-line `activityLine` used by the car.
- `HttpBridgeClient` parses `activity` from history messages (only the four bridge fields;
  reasoning and tool output are never read), reports pending-turn `activity` through
  the four-argument `say(sessionId, text, onPartial, onActivity)`; the three-argument
  overload delegates with an empty callback. Activity clears on a transport retry.
  `pendingTurn(sessionId)` reads `GET /sessions/<id>/turn` and returns
  `PendingTurn(activity)` only while the response says `pending`. `Message.activity`
  round-trips through `FileChatCacheStore`.
- `ChatState.activity`/`activityState` is `None` outside a turn, `Thinking` while waiting
  without a tool, and `Running` for the latest tool; it clears on success and failure.
  `load()` checks `pendingTurn` (unless a local send is waiting) so a chat opened during
  a turn started elsewhere shows that turn's activity; a pending turn without a tool is
  `Thinking`, never an older history message's activity. While `pendingElsewhere` is
  true, the shared `ChatController` polls `refreshPending()` every `ACTIVITY_POLL_MS`
  (1 s) in its own poll loop (the car `ChatScreen` keeps its own loop), updates the tool
  activity and reloads history once the remote turn ends (a reachable HTTP error such as
  the bridge's 502 for a failed turn also ends it; transport failures are retried).
  `AeChatScreen` has no polling loop. `send()` clears
  the remote pending flag only on success and re-queries `pendingTurn()` after a rejected
  HTTP send, so a 409 keeps the remote activity box visible. `PhoneChatUi.activity` feeds
  `AeChatScreen`: a
  `surfaceSunken` box under the newest message shows the readable label plus up to three
  input lines, or a spinner with `Denkt nach…`; nothing is rendered when hidden. Car
  `buildChatTemplate(activity = ...)` adds one `Row` with `activityLine`, `ChatScreen` no
  longer treats a running turn as full-template loading so the line stays visible, and a
  conversation reply while `state.waiting` is sent like any other; when sending fails
  `ChatScreen.reply` shows a `CarToast` with `state.error` or `Message not sent. Try again.`
  (the notification-reply service still posts `postReplyFailureNotification`).
- Tests: `commonTest/ActivityTest.kt`, `ChatStateTest` transitions including pending-turn
  load, refresh-to-done and rejected-send activity, `HttpBridgeClientTest` pending/history activity, pending-turn parsing
  and transport clear, `FileChatCacheStoreTest` roundtrip and `car/ChatTemplateTest`
  activity row; `ChatControllerTest` covers the pending poll loop and `Denkt nach…` comes
  from `PhoneChatUi.activity`, checked in shared tests; no phone E2E test waits for it.

## Phone session list UI, Add Existing and local delete (#140, 2026-12-22)

- `Session` gains `updated` and `pages: List<SessionPage>(url, title, updated)` with
  `lavishPageUrl()`/`hasLavishPage`; `HttpBridgeClient` parses `updated` and `pages` (page
  falls back to the last entry). `ChatListEntry`/`SessionsFlow`/`PhoneSessionsState` keep
  the latest page URL when an update carries only `pages`.
- `commonMain/AddExisting.kt` holds `AddExistingState` (visible rows filtered by
  case-insensitive title, `empty`), `filterSessionsByTitle` and `AddExistingFlow`:
  `serverSessions(limit, offset, historyLimit)` in `ServerSessionsApi` asks
  `HttpBridgeClient` to request the prefix through `sessionsWithMessages` and drop
  earlier pages; pages are 20 rows, sorted
  newest first, prefetch at 5 from the end, `loadMore`, `retry` (first page or failed
  next page) and errors that keep loaded rows. `AeAddExistingDialog` renders the search,
  list, loading/empty/error states and rows with kind icon, title, preview and updated
  time; picking a row closes the popup and calls `SessionsFlow.addExisting` (add + open).
- `AeSessionsScreen` puts half-width `+ New Session` and secondary `Add Existing` side by
  side (both disabled and muted when `ConnectionStatus.offline`), adds the Lavish page
  indicator (`session_page_<id>`; it sets `semantics(mergeDescendants = true)` so the
  clickable row Surface does not swallow its test tag in the merged Compose tree) and
  wraps each row in Material3 `SwipeToDismissBox`
  with a red `Delete` background (`session_swipe_delete_<id>`, right-to-left only) that
  opens the local-removal confirmation dialog; the overflow `Remove from list` stays.
- Tests: `commonTest/AddExistingTest.kt` (filter, first page/newest order, next-page
  prefetch, retry, errors, query), `ConnectionStatusTest.offline`,
  `HttpBridgeClientTest.sessionsParsesPagesAndUpdated`, `ChatListTest`, plus phone E2E
  `addExisting_searchesAddsOpensChat_andShowsLavishPageIndicator` and
  `swipeRevealsDelete_andConfirmsOnlyLocalRemoval`; FakeBridgeServer honours
  limit/offset and emits `updated`/`pages`. The Add Existing E2E waits for a rendered
  load state (row, error, empty or loaded list), reopens the dialog once when the
  emulator rendered no frame for 15 s, and fails at once when the dialog rendered
  without the row; it never just raises the timeout.

- Lavish page buttons (#142, decisions #119/#120/#122, round 5 Q4, 2026-12-22):
  `Message` and `Reply` carry the bridge `page` URL (`HttpBridgeClient` parses it
  from history, turn and reply-user JSON; `FileChatCacheStore` round-trips it;
  `ChatState.send` keeps it on the assistant turn). `commonMain/LavishPages.kt`
  extracts `:4387/session/<key>` URLs from agent message text with the bridge's
  Markdown/punctuation rules (`extractLavishUrls`, `isLavishUrl`), attaches all of
  them per message in order, uses the bridge `page` field as an extra URL and falls
  back to the next agent message at or after a stored page's `updated` time when a
  page has no URL in any message (`messagePageButtons`). Titles come from
  `Session.lavishPages` (the `pages` list, or a synthetic entry from `page`), so a
  stored page title update changes the label; URLs keep coming from the message
  text and use `LAVISH_PAGE_FALLBACK_TITLE` (`Lavish page`) when no session entry
  names them. `AeChatScreen`
  replaces the header `Open page` row with per-message icon+title `OutlinedButton`s
  using `AeIcons.Page`: stacked below the message on narrow layouts and beside it
  from `LAVISH_BUTTONS_BESIDE_MIN_WIDTH_DP = 600f` (pure `lavishButtonPlacement`),
  disabled while VPN or bridge is offline (`lavishButtonsEnabled`, tested in
  `LavishPagesTest`). `PhoneChatScreen` opens the existing fullscreen WebView
  dialog from a button; `PageOverlayState` in `PhoneChat.kt` now tracks
  `title`/`status` (`Loading`, `Loaded`, `Failed`)/`error` with
  `loaded`/`failed`/`retry`/`close`, and the dialog shows a loading spinner, error
  text with Retry (reloads the Tailnet review URL) and Close, with test tags
  `message_page_<url>`, `page_overlay`, `page_loading`, `page_error`, `page_retry`,
  `page_close`. Session-list indicator stays based on `hasLavishPage`.
  Tests: `commonTest/LavishPagesTest.kt` (extraction, multiple buttons + titles,
  message `page` field, next-message fallback, placement threshold, offline
  disabled), `PhoneChatUiTest` overlay transitions, `HttpBridgeClientTest`
  history/reply `page` parsing, `FileChatCacheStoreTest` page roundtrip,
  `ChatStateTest.sendKeepsLavishPageOnTurnMessages` and phone E2E
  `lavishMessageButtons_openPopupAndDisableOffline`.
- Lavish page metadata persistence (round 2): `ChatListEntry` carries
  `pages: List<SessionPage>` (url, title, updated) and `FileChatListStore` writes/reads
  it, so a cold/offline start keeps titles and older pages; `updatedFrom` keeps cached
  pages when a server update omits them, and `toSessions` falls back to cached pages and
  page URL. `PhoneApp` and `DesktopApp` prefer the refreshed list state
  (`cached.pages.ifEmpty { active.pages }`, `cached.lavishPageUrl() ?: active...`) so
  page title/url updates reach an open chat. `LavishPages.kt` accepts an uppercase HTTP
  scheme (`[hH][tT][tT][pP][sS]?://`) in both extraction and validation to match the
  bridge's `urlparse` rules.
  `ChatListTest` fixtures for `messagePageButtons` must use real Lavish URLs
  (`http(s)://host:4387/session/<key>`); plain `https://example.test/one` links are
  ignored by design.

- Car E2E driver hardening (round 4, 2026-12-22): `enable_developer_mode` matched
  dialog buttons with the substring `Ui.find("Allow")`, which hit the
  "Allow Android Auto to send your notifications..." row description, toggled that
  setting off and broke out before Version was tapped 10 times, so developer mode was
  never enabled and the overflow had no `Developer settings` entry. Dialog buttons now
  use exact matching (`Ui.find_button`), an unexpected `Turn off notifications?` dialog
  is cancelled, and the overflow menu is retried (`find_overflow_item`). `Dhu.screenshot`
  stops early on the DHU log line `Don't have video focus`, and `connect_dhu` taps a
  visible onboarding button before the first screenshot because the onboarding dialog
  withholds video focus.

- Car Lavish page templates (#143): shared `CarPage.kt` models the bridge page
  (`CarPage`, `CarPageBlock.Text/Rows/Radio/Buttons/Input/Image`, `CarPageRow`,
  `CarPageOption`, `CarPageButton`, `CAR_PAGE_PHONE_HINT`), `CarPageState` loads and
  forwards interactions (`CarPageApi.carPage` / `interactCarPage`, implemented by
  `HttpBridgeClient` on `/sessions/<id>/car-page` and `/sessions/<id>/page/interaction`).
  Car `CarPageTemplate.kt` renders `ListTemplate` (API 7 default), `SectionedItemTemplate`
  when host API >= 8 and the page has radio groups, `PaneTemplate` for short
  non-interactive pages (<= 4 rows, <= 2 actions), `MessageTemplate` for loading,
  errors and unsupported-only fallback, and `SearchTemplate` for text inputs.
  `bridge.py` owns the car row budget (`CAR_PAGE_MAX_ROWS = 6`, host default list
  limit) and row text caps (`CAR_PAGE_ROW_TITLE_MAX = 80`,
  `CAR_PAGE_ROW_TEXT_MAX = 120`) and delivers the final rows; `CarPageTemplate.kt`
  lays the delivered rows out without local truncation, prepends only its status and
  interaction-error rows, and never sets loading spinners for page states. The bridge
  reserves rows for the car-added status/error rows and plans the microphone/input,
  content and phone-hint rows, including the `Speak answer` microphone row,
  `More fields on the phone` summary and fallback summary + phone hint. Pane pages
  render the delivered non-interactive rows plus status rows as title-only rows and show
  the delivered page image once on the pane itself, never also as a row icon. The chat template caps its
  item list at six (`CHAT_MAX_ITEMS`), keeping the conversation, activity and error rows
  and filling remaining slots with page, load-older and history rows, and `ChatScreen`
  derives the open page URL/title from newer chat messages (`latestPageButton`) before
  falling back to the session snapshot. A single input is the bottom `Speak answer` row
  (microphone icon), multiple inputs each open their own `CarPageInputScreen`, and
  inputs beyond the bridge budget collapse into the `More fields on the phone` row
  carrying the phone hint, with the last visible input row keeping the microphone icon.
  An interaction error on a loaded page is shown as a tappable reload row above the
  content; the next successful interaction clears it. `CarPageState.interact` resets its
  lock in `finally` and rethrows `CancellationException` without setting an error, so
  cancelling an input screen cannot leave the page locked. `CarPageInputScreen`
  shares the parent's `CarPageState` and reports the updated page back through
  `onUpdated`; every draft change invalidates the template so the Send answer row
  enables as soon as speech recognition fills the field. It uses `SearchTemplate` with
  `setShowKeyboardByDefault(false)` so the host speech-to-text input is primary and the
  keyboard stays optional when parked; after submit it pops back and `CarPageScreen`
  schedules a bounded background reload (`CarPageState.refresh`, 1.5 s and 4 s) sending
  local input/radio state with `POST /sessions/<id>/car-page` so the bridge overlays it
  on fresh HTML and recomputes rows while agent page updates arrive. `CarPageScreen`
  also schedules that refresh after radio/button interactions, and interactions send the
  same local form state so overlays keep rows in sync. `bridge.py` allocates text block
  ids through `unique_id` (no collision
  with `<input id="text-N">`), and a text block or heading cut at
  `CAR_PAGE_TEXT_MAX = 240` records `more text` in the fallback so the car shows the
  phone hint. Unreferenced session pages attach before explicit page buttons on the
  same assistant message, so `latestPageButton` picks the page the message names.
  `ChatTemplate` has an `Open Lavish page` row when the session has a page
  (`pageTitle` parameter), pushing `CarPageScreen`. Tests:
  `commonTest/CarPageStateTest.kt`, `car/CarPageTemplateTest.kt`,
  `HttpBridgeClientTest` car page parse/request tests, `ChatTemplateTest` page row,
  and Python `CarPageHtmlTest` + `BridgeHttpTest` car-page routes.

## Car model picker (#144, 2026-12-23)

- `ChatTemplate` takes `modelLabel`/`onOpenModel` and shows a `Model` row (current
  model label, within the six-item budget) that pushes `ModelPickerScreen`; `ChatScreen`
  owns one shared `ModelPickerFlow` for the session with `FileModelRecentsStore`
  (`model-recents.json` in car `filesDir`).
- `ModelPickerTemplate.kt` builds a `SearchTemplate` (`Search models`, keyboard off by
  default, back header action, `MODEL_PICKER_MAX_ITEMS = 6`, the host list limit):
  status/error/switching and loading rows, recent models first (`Recently used`, one
  row each that selects the stored recent variant), provider groups below, current model
  and variant marked `Current`, variant rows for provider models (model row selects the
  default variant), and a `More models — search to narrow` row when entries exceed the
  six-row budget. The voice-search callback filters recents/groups, selects a unique
  model match on submit (default variant) without resetting the current model.
  `ModelPickerScreen` reloads on open and VPN reconnect, disables rows while switching
  and pops on a successful switch only while the screen is not destroyed; only the
  current session is switched through the shared bridge flow.
- Shared `ModelPicker.kt` adds `modelVariantLabel`, `uniqueModelMatch` and change
  listeners on `ModelPickerFlow` so the chat and picker screens both refresh. A
  `changeEpoch` bumped on switch start and success keeps an older in-flight `load()`
  from overwriting a newer switched model.
- Tests: `car/ModelPickerTemplateTest.kt` (template rows, search, states, limits),
  `car/ModelPickerBridgeTest.kt` (switch session call and recents),
  `ChatTemplateTest` model row, shared `ModelPickerTest`.
- Car template unit tests drive host callbacks through the real delegates:
  `Row.onClickDelegate` is `OnClickDelegate` (`sendClick(OnDoneCallback)`), and
  `SearchTemplate.searchCallbackDelegate` is `SearchCallbackDelegate`
  (`sendSearchTextChanged(text, OnDoneCallback)`, `sendSearchSubmitted(text, OnDoneCallback)`),
  with `object : OnDoneCallback {}`. In JVM tests the library's `ThreadUtils.runOnMain`
  runs synchronously because the stubbed `Looper` getters both return null.

## Car Add Existing (#145, 2026-12-23)

- The car session list has an `Add Existing` row below `New session` (disabled while
  `ConnectionStatus.offline`); selecting it pushes `AddExistingScreen`. The screen uses
  the shared `AddExistingFlow`/`AddExistingState` in a voice-friendly `SearchTemplate`
  (keyboard off by default, title search, newest-first server sessions from
  `serverSessions(limit=20, offset, historyLimit=1)`). `AddExistingState` now carries
  `unreachable` (transport failures only) so the car derives its status and retries on
  VPN reconnect. Rows show the session title and plain-text preview as delivered and
  let the host wrap/clip visually (no local truncation), blank titles use
  `Untitled session` and empty previews `No messages yet`; loading, empty
  (`No server sessions`/`No sessions found`), reachable error/retry and offline status
  rows stay within `ADD_EXISTING_MAX_ITEMS = 6`, and a truncated list ends with
  `More sessions — search to narrow`. A failed load-more error suppresses the loading and
  more-hint rows (empty search result shows `No sessions found` beside the error).
  The session list likewise stays within `SESSION_LIST_MAX_ITEMS = 6`.
- Picking a session calls back into `SessionsScreen.addExisting`: it pops the picker and
  calls `SessionsFlow.addExisting`, which adds the session to the device-local list,
  updates the shared state and opens `ChatScreen` or `DecisionScreen` by kind so back from
  the opened session returns to the session list. Car removal remains local only (no
  server DELETE).
- Tests: `car/src/test/.../AddExistingTemplateTest.kt` covers row budget/truncation,
  selection, loading/empty/error/offline states and search callbacks;
  `SessionListTemplateTest` covers the Add Existing row and selection index mapping;
  `CarSessionsStateTest` covers only the pending-delete projection; shared
  `SessionsFlowTest` covers the car list, Add Existing, create and delete path;
  shared `AddExistingTest` covers `unreachable`.

## Car session list paging (#168, 2026-12-26)

- `SessionsScreen` queries `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)`
  once (`contentLimit`, fallback 6, bounded to `SESSION_LIST_MAX_ITEMS = 6` because the
  DHU reports 1000), logs `getContentLimit=<host value>` under tag `CarE2E`, and passes
  `page`/`listLimit` to `buildSessionListTemplate`. Reloading resets the page to 0;
  `nextPage()` is bounded by
  `SESSION_LIST_MAX_PAGES = 3` (the official paged-list sample uses 2; the bound stays
  inside the host's five template steps per task).
- `sessionListPage(sessions, capacity, page, maxPages)` is pure and tested: earlier pages
  keep one slot for the clickable `More sessions` row, the last page fills the remaining
  capacity when everything fits, and pages past the bound clamp to the last page. The
  bound does not silently drop sessions: when sessions remain past it, every bounded page
  keeps `pageSize` cards and the last page uses its trailing slot for
  `sessionListHiddenMoreTitle(hidden)` (e.g. `4 more sessions — search`). That row calls
  `SessionsScreen.openLocalSessions()` and pushes `LocalSessionsScreen`, a `SearchTemplate`
  with `buildLocalSessionsTemplate` over all local sessions (title search, clickable
  `sessionRow`s with title/kind/time/preview, six-row budget, rows select and open in one
  step). With `capacity = 1` and more than one session the single slot is the search row.
  Status rows still shrink capacity; the search row makes the truncated sessions reachable
  instead of the old claim that three pages cover the ten-session fetch offline.
  `SessionSelection.More` and `SessionSelection.Search` map through the list selection
  listener (same reason as Retry: Car App rejects rows with own click listeners next to a
  selectable list). `SESSION_LIST_MAX_ITEMS` stays the fallback constant.
- `AddExistingTemplate.sessionRow` (made internal so the local picker reuses it) shows
  title plus `Kind · HH:mm · preview` (in that order, truncated with `carRowText`; kind
  labels are General/Decision/Work/Factory, the time is omitted when `updated` is 0),
  keeping `No messages yet` and `Untitled session` fallbacks. The car formats the time
  locally with `java.time` (car minSdk 26) instead of importing the Compose-side
  `formatTime`. `AddExistingScreen` logs `addExistingPicker loading=... visible=... query=...
  hasMore=... first=<id>|<title>|<kind>|<updated>` under `CarE2E`; a debug-only global
  setting `ae_debug_car_search_query` (`debugCarSearchQuery`, ignored in release) prefills
  the picker query for the E2E.
- Session list template logs `sessionsList page=X/Y cards=N more=... hidden=N first=<id>`
  under tag `CarE2E`; `SessionsScreen` logs `openSession=<id> kind=...` and
  `addExistingPicked=<id>`. `SessionsScreen` passes its debug-configured `BridgeClient`
  into `ChatScreen` and `DecisionScreen` (create, open and Add Existing), so debug builds
  open chats and decisions against the same bridge as the list; earlier the screens
  fell back to `HttpBridgeClient()` and ignored `ae_debug_bridge_url`.
- E2E: `.github/scripts/car-fake-bridge.py` serves eight sessions (newest first, with
  `updated` timestamps, sliced `limit`, and records `DELETE` without allowing it).
  `android_auto_e2e.py` seeds 20 local chat entries via `adb shell run-as` into
  `files/local-chats.json` before the app starts (seven mirroring the fake bridge plus
  `ses_car_9..21`), logs `getContentLimit`, asserts page 1 renders cards and `more=true`,
  opens Add Existing (tap at the Add Existing row in the 720p DHU list; a scan starting
  at New session created a session and the immediate back raced the push, after which
  the DHU transport dropped) and waits for a logged result row (`visible=8`, `Road trip
  notes`, kind, updated time), returns, sets the debug search query to `tire`, reopens
  the picker and asserts the filtered `ses_car_8|Tire check|work|...` row, taps that
  result (scan from y=110 down the result column), asserts the chat history request, the
  `openSession`/`addExistingPicked` log and the local chat list containing `ses_car_8`,
  then returns and walks rotary focus to `More` until page 2 logs different cards,
  starting each candidate rotation count from a fresh list. The DHU runs with
  `-i hybrid`; in its default touch-only mode `dpad` commands send nothing, so rotary
  focus never reached the More row and the step failed. A tap on the empty header resets
  rotary focus before each candidate count (6 for row stops, 12/15 with card action
  buttons as stops, plus the off-by-one variants). `SessionsScreen.requestDelete` logs
  `deleteConfirm=<id>` so a wrong rotary click on a card's Remove action is backed out
  before the next candidate. Each attempt truncates
  `fake-bridge-requests.log` before starting the fake bridge, otherwise reruns in the
  same emulator matched the previous attempt's `GET /sessions` and believed the app had
  opened before actually clicking it. It asserts no `DELETE /sessions` and saves DHU
  screenshots/logcat.
- Unit tests: `SessionListTemplateTest` covers the More row advancing instead of opening
  a hidden session, page 2 showing the remaining sessions, the three-page bound with
  hidden count/search selection, offline status rows still reaching seven sessions via
  the search row, host limit capacity and `sessionSelection` mapping for More/Search;
  `LocalSessionsTemplateTest` covers the local search picker; `AddExistingTemplateTest`
  covers the kind/time row text.

## Shared BridgeProtocol (#215, 2026-12-27)

- `shared/commonMain/.../BridgeProtocol.kt` owns the Lavish URL rules
  (`isLavishUrl`, `extractLavishUrls`, `messagePage`); `LavishPages.kt` delegates to it.
- `shared/jvmCommonMain/.../BridgeProtocolCodec.kt` owns JSON encode/decode for
  `Session`, `Message`, `SessionPage`, `HistoryUpdate`, `HistoryPage`, `DecisionCard`,
  `CarPage`, `ModelInfo`, `PendingTurn` and `Reply` (plus `ToolActivity`).
  `HttpBridgeClient` delegates all wire parsing to this codec while keeping its legacy
  response guards. #217 moves the request bodies, tool calls, model refs and the chat
  list/cache and model recents files onto the same codec; corrupt store files still
  fall back to null/empty.
- Wire fixtures live in `fixtures/bridge/*.json` and are read by both
  `tests/test_project.py` (`BridgeProtocolFixtureTest`) and
  `shared/src/desktopTest/.../BridgeProtocolFixtureTest.kt`. That Kotlin test finds the
  repository root by walking up from `user.dir` to `settings.gradle.kts`.
- `bridge.py` `LAVISH_PAGE_RE` is case-insensitive so its extraction matches
  `is_lavish_url` and the Kotlin rule for uppercase schemes.

## Shared codec move (#217, 2026-12-27)

- `HttpBridgeClient` encodes every request body and decodes tool calls, session
  detail/tree, model refs and error bodies through `BridgeProtocolCodec`; no
  `org.json` model building remains outside `BridgeProtocolCodec` in shared main code.
- `FileChatCacheStore`, `FileChatListStore`, `FileModelRecentsStore` and
  `FileAnswerSeenStore` use the codec; a corrupt or structurally invalid file still
  falls back to null (cache), an empty list (chat list, recents) or a default
  `AnswerSeen` (seen store) as before.
- `HttpBridgeClientTest` includes fixture-backed codec tests that need no HTTP server;
  `FileChatListStoreTest` covers structurally corrupt list files.

## Fake bridge fixtures (#216, 2026-12-27)

- The shared wire fixtures live in `fixtures/bridge/*.json`. Both fake bridges load
  fixtures from there instead of hand-encoding models: `.github/scripts/car-fake-bridge.py`
  reads `models.json` and `session-with-pages.json` relative to the repository, and
  `FakeBridgeServer.kt` reads the same two files from the androidTest assets wired in
  `app/build.gradle.kts` (`sourceSets.androidTest.assets.srcDir("../fixtures/bridge")`).
- Both fakes keep their routes and request recording. The phone fake serves the fixture
  session until a test calls `addSession`, so the fresh-install E2E sees the fixture
  session and a fixture change shows up there; the car fake serves `/sessions`,
  `/sessions/<id>/history` and `/models` from the fixtures. Dynamic phone models
  (sessions, messages, history updates, decision cards, replies, pending turns) are
  encoded through `BridgeProtocolCodec`; the fakes no longer build those JSON shapes
  themselves.
- The phone fake resolves fixture sessions in `/history`, `/history/hash` and `/say` as
  well as the list/tree routes, so opening a fixture session from Add Existing loads its
  messages and a reply appends to the fixture copy in memory. The E2E
  `addExisting_showsFixtureSessionFromSharedFixtures` opens the fixture row and asserts
  the fixture message and history request.
- `tests/test_fake_bridges.py` checks the car fake's fixture-backed responses and that
  both fakes reference the same fixture files. The phone fake's fixture loading is only
  exercised by the Android E2E suite.


## Phone foreground watch (#199, 2026-12-23)

- `MainActivity` starts `PhoneWatchService` (`startForegroundService`, `START_STICKY`,
  `foregroundServiceType="specialUse"`, `WAKE_LOCK`) with the current bridge URL and the
  debug VPN override. The service owns a `Dispatchers.IO` scope, a low-importance channel
  `agent-everywhere-watch` and the standing notification `Agent Everywhere läuft` with a
  `Stop` action; `onTaskRemoved` keeps it running. The loop polls all sessions at
  `WATCH_IDLE_POLL_MS = 10 s` when no turn is pending, switches to `WATCH_POLL_MS = 1 s`
  and holds the partial wake lock only while a turn is pending, not timed out, and the
  connection is `WATCHING`; a timed-out turn or an offline bridge releases the lock and
  falls back to the idle interval (a late answer is still found), and the standing
  notification is only re-posted when its text changes. With no local sessions it
  re-reads `local-chats.json` without network calls or a wake lock. The bridge URL and
  debug override persist in `phone-watch` prefs so a sticky restart resumes without the
  activity.
- Shared `PhoneWatcher` (`shared/commonMain/PhoneWatch.kt`) polls `pendingTurn` for the
  device-local sessions from `local-chats.json`, holds the loop outside Compose, seeds its
  answer baseline from the last assistant message in `history(limit = 5)` when a session
  is first seen (not from the local list preview, which is often the user's message),
  calls `history` on every poll without a pending turn (not only when an observed pending
  turn ends), so a turn that starts and ends between two idle polls is still reported,
  and reports only a changed assistant answer. `WatchSession` carries only id, title and
  kind. A transient 5xx history response keeps the pending turn for the next poll; only
  a successful fetch or a definite 4xx clears it. The default clock is
  `currentTimeMillis()` (commonMain expect / jvmCommonMain actual, like `ioDispatcher`).
  `WATCH_ANSWER_TIMEOUT_MS = 5 min` reports a pending turn once through the standing
  notification and a timeout notification; `VPN offline`, `Bridge unreachable`,
  `Waiting for an answer`, `No answer after 5 minutes` are the visible states. The
  `seen`/`pendingSince`/`timedOut` snapshot is persisted in `phone-watch` prefs and
  `PhoneWatchTest` covers answer dedupe, a turn finishing between two idle polls,
  restart, timeout, failed turns, transient history errors and offline states.
- `postAnswerNotification` keeps a durable last-64 SHA-256 answer ledger in
  `answer-notifications` prefs through `AnswerLedger` (`car/AnswerLedger.kt`, with
  `answerNotificationKey` and a small `AnswerLedgerStore` interface), so phone chat, car
  chat, notification replies and the background service never post the same
  session/time/text answer twice; a duplicate ledger hit returns `true` so an
  `AnswerWatcher` caller records the answer as delivered. The phone service hands
  answers to `postAnswerAndRemember`, which also records them in `answer-watch.json`,
  so the 10-second foreground watch and the 15-minute #165 job share state and never
  double-post. `AnswerLedgerTest` covers duplicate, persistence and
  64-key eviction; the instrumented `watchService_showsStandingNotification_withStopAction`
  checks the standing notification and its Stop action.
- Battery exemption: `PhoneBackground.kt` exposes `isBatteryOptimizationIgnored`,
  `openBatteryOptimizationSettings` (request intent with settings fallback),
  `BatteryExemptionBanner` and `BatteryExemptionDialog`. While the app is not exempt the
  phone session list shows a banner below the header (`Allow background so answers are
  noticed` with `Set up`, test tag `battery_banner`); tapping it opens the dialog (tag
  `battery_dialog`) which explains why and how to grant it. There is no `Background`
  header action. The manifest declares `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`,
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and `WAKE_LOCK`; `POST_NOTIFICATIONS` keeps its
  existing missing-only request in `MainActivity`.

## Shared BridgeClient role split (#208, 2026-12-27)

- `shared/commonMain/.../BridgeClient.kt` splits the old 21-method `BridgeClient`
  interface into role interfaces with abstract capabilities (no default method returns
  `null`, an empty list or a no-op): `SessionCreateApi`, `ServerSessionsApi`,
  `SessionListApi`, `SessionDeleteApi`, `SayApi`, `ChatHistoryApi`, `ChatApi`,
  `DecisionApi`, `CarPageApi`, `SessionTreeApi`, `PageApi`, `ModelApi` and `ChannelApi`.
  `BridgeClient` remains only as the combined interface for screens that share one
  HTTP client. `SayApi` keeps delegating `say(sessionId, text)` /
  `say(sessionId, text, onPartial)` overloads that call the four-argument method, plus
  `sayAudio` (default throws `UnsupportedOperationException`).
- Consumers take the narrowest role they call: `ChatState(client: ChatApi)`,
  `ChatController(chat: ChatApi, models: ModelApi)`,
  `SessionsFlow(client: SessionListApi)`, `AddExistingFlow(client: ServerSessionsApi)`,
  `ModelPickerFlow(client: ModelApi)`, `DecisionPageFlow`/`DecisionState(client:
  DecisionApi)`, `CarPageState(client: CarPageApi)`, `AeSessionTreeScreen(client:
  SessionTreeApi)`, `createCarSession(client: SessionCreateApi)`,
  `sendReply(client: SayApi)` and `syncChannel` on `ChannelApi`.
- `HttpBridgeClient` implements all roles without HTTP changes; `serverSessions` keeps
  its old prefix-slicing behavior through `sessionsWithMessages` now that the interface
  default is gone.
- Test fakes implement one role each (11 fakes shrunk from full `BridgeClient` to the
  role their subject uses).

## Chat controller (#213, #214, 2026-12-27)

- `commonMain/ChatController.kt` composes `ChatState` with `ModelPickerFlow` for one
  session and has no Compose UI. `shared` commonMain depends on `compose.runtime`, so
  `ChatState` and `ModelPickerFlow` use `mutableStateOf` snapshot state (`car` depends on
  `shared` and gets `compose.runtime` transitively). It exposes the chat `state`, `modelState`, change
  listeners (forwarding both composed states, no revision counter) and the actions
  `load`, `loadOlder`, `send`, `refreshPending`, `handleControlEvent` (host handler
  first, otherwise a button prompt through `markdownControlPrompt`), `loadModels`,
  `selectModel` and `onVpnChanged` (reconnect retry through
  `shouldReloadOnVpnReconnect` plus model reload). `onAssistantAnswer` fires only for a
  successful send; a failed send leaves the error on `ChatState`. The controller owns
  the pending-turn and inbox poll loop (`ensurePendingPolling`, one check at a time every
  `ACTIVITY_POLL_MS` while `state.pendingElsewhere` or `state.waiting`; it refreshes the
  inbox too while a turn runs, and `start()` refreshes the inbox once when the chat
  opens) and the host callbacks `onAssistantAnswer`/`onControlEvent` are mutable
  properties so the screen can refresh them each composition. `ChatState.load()` applies
  a pending turn before it notifies listeners, so the first load of a chat starts the
  poll loop for a turn running elsewhere. `close()` cancels the poll job when the screen
  drops or replaces the controller. (`AeDecisionPage` still uses
  `DecisionPageFlow` and `rememberReconnect`; the car `ChatScreen` keeps its own poll
  loop.)
- `AeChatScreen` renders the pending list from `PhoneChatUi.pending` (each row with Edit
  and Cancel; Edit cancels the inbox item and restores its text in the composer) and
  only reads `ChatController` state and calls its actions: the controller
  is remembered per session and started once (`start` loads history/models and arms VPN
  reconnect), a `SideEffect` forwards later VPN changes to `onVpnChanged`, and a
  `DisposableEffect` calls `close()` on dispose so a replaced session's poll stops.
  Chat and model state is snapshot-observable (`mutableStateOf` in `ChatState` and
  `ModelPickerFlow`), so the screen reads it directly with no revision tick or
  screen-side polling loop. Layout, focus, link/page chooser, scroll-to-newest and the
  pull-refresh frame hold stay in the screen. `PhoneChatScreen`, `DesktopChatScreen` and
  the car `ChatScreen` keep their existing surfaces.
- Unit tests in `commonTest/ChatControllerTest.kt` cover load, pending polling and
  refresh, reconnect, control events, failed send, model choice, older pages, listener
  removal and closing the controller; the instrumented E2E suite keeps layout, gestures,
  navigation and screen wiring.

## Background answer notifications (#165, 2026-12-23)

- `AnswerWatch.kt` in `shared/commonMain` finds agent answers that finished since the
  last poll: `AnswerSeen`/`AnswerSeenStore` keep one fingerprint per session
  (`answerFingerprint` = `time:length:hashCode`, because the bridge may reuse a
  timestamp). A session seen for the first time with an answer already there only
  remembers it (old answers after a fresh install are not news); a session seen without
  an assistant answer is stored as `UNANSWERED_SESSION` (`"unanswered"`), so its first
  answer is still reported. A changed newest assistant message is reported once.
  `markHandled` records a dismissed card but keeps a newer stored answer.
  `FileAnswerSeenStore` (`jvmCommonMain`) persists it as `filesDir/answer-watch.json`.
- `AnswerWatchJobService` in the car module polls through `JobScheduler` (15 minutes,
  the platform minimum, network-any, persisted) with
  `sessionsWithMessages(limit=10, historyLimit=5)` and posts one `MessagingStyle` card
  per session through `postAnswerNotification`, with `setOnlyAlertOnce(true)` and the
  session's recent messages. `AnswerWatcher.pollAndDeliver(sessions, isPending,
  deliver)` (the plain `poll` delegates with an always-successful delivery) skips a
  session whose `client.pendingTurn(id)` is not null: its newest assistant message is
  only the partial preview of a running turn, and recording it would hide the finished
  answer. A pending check that throws (the bridge answers 502 while a failed turn is
  stored) is caught per session and treated as pending, so one broken turn cannot kill
  the whole watch. The check runs only for a session that is new or whose answer changed,
  so an unchanged poll costs no extra request. `deliver` posts the card and returns
  whether it arrived; a failed or
  throwing delivery keeps the old fingerprint, so the next poll retries the answer
  instead of losing it (a blocked channel or a `notify` failure cannot swallow it).
  `scheduleAnswerWatch` runs from `MainActivity.onCreate` and
  `AgentEverywhereCarAppService.onCreate`, so car-only installs schedule it too, and it
  returns early while the job is already pending so opening the app cannot restart the
  15-minute period; `ANSWER_WATCH_JOB_ID = 165` is what the car E2E forces with
  `cmd jobscheduler run -f`.
- The seen map is capped at 200 sessions (oldest fingerprints by answer time dropped),
  so `answer-watch.json` does not grow with every session ever seen.
- Channel `messages` stays HIGH; `messages_open` (LOW) is used while
  `ChatVisibility.isOpen(sessionId)` is true. `VisibleChat` is the default
  `ChatVisibility` adapter and keeps one id per surface (`carSessionId`,
  `phoneSessionId`); `pollAnswerWatch`/`postAnswerAndRemember` take a
  `ChatVisibility` so a test or another surface can pass its own. The car
  `ChatScreen` clears it on `ON_STOP`, the
  phone `PhoneChatScreen` observes `LocalLifecycleOwner` (`ON_START`/`ON_STOP`) because
  its composition survives Home or a locked screen. An answer that arrives while its
  chat is open makes no heads-up. In the car the host provides play-aloud for a
  `MessagingStyle` notification; the app supplies reply and mark-as-read.
- Mark-as-read cancels the card and records its `EXTRA_ANSWER_FINGERPRINT` through
  `AnswerWatcher.markHandled`, so the watch cannot post it again. In-app answer posts go
  through `postAnswerAndRemember`, which passes that fingerprint to the card and records
  it on `Dispatchers.IO`, so a later poll does not repeat the card and mark-as-read works
  there too; it also uses `setOnlyAlertOnce(true)` and the quiet channel while the chat is
  open, like the background post. `notificationsAllowed(context, quiet)` counts a
  channel at `IMPORTANCE_NONE` as disabled, not only the app-level switch: a post that
  cannot be shown is logged instead of dropped silently, and the car session list shows
  `NOTIFICATION_HINT` through the same check.
- `POST_NOTIFICATIONS` is requested by `MainActivity` at first start and declared in the
  app manifest; `RECEIVE_BOOT_COMPLETED` keeps the persisted job alive across reboots.
- Tests: shared `AnswerWatcherTest` (detection, first answer of an unanswered session,
  pending-turn skip, pending asked only for new/changed answers, undelivered answer
  retried, mark-handled, cap) and desktop `FileAnswerSeenStoreTest`; car
  `CarNotificationsTest` (plain-text lines, quiet channel, stable id). Phone E2E
  `backgroundAnswerWatch_postsOneMessagingCard_andDoesNotRepeatIt` waits up to 5 s for
  `activeNotifications` to contain the card (the notification service posts
  asynchronously) and asserts the MessagingStyle content, the reply action,
  `FLAG_ONLY_ALERT_ONCE`, the quiet channel while the chat is open and a content intent
  (tapping opens the session). Car E2E waits for `answer-watch.json` to be seeded and to
  change instead of sleeping, takes the expected answer text from the fake bridge's
  `/say` response, writes `dumpsys-notification.txt` and screenshots the DHU only after
  the shade entry matched, within `HUN_WINDOW = 8 s` of the first match so the
  short-lived heads-up is kept: the first successful shot inside that window becomes
  `16-dhu-notification.png`, and once the window has passed the run fails instead of
  copying a stale frame that shows no heads-up.

## Car template limits (#218, 2026-12-27)

- Verified from the Car App Library docs/source (no car run): `ListTemplate` rows come
  from `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)`; the library default
  and minimum is 6 (`content_limit_list` in `integers.xml`), the host may allow more, and
  `ListTemplate.Builder.build()` keeps at most 100 items (`MAX_ALLOWED_ITEMS`). Row title
  is mandatory and up to 2 lines (wrapped or after a line break) per the Rows design
  guide (https://developer.android.com/design/ui/cars/guides/components/row); the
  `setTitle` javadoc states no line count. `Row.addText` secondary text is up to 2 lines
  in a `ListTemplate` (two strings: one line each; one string: wraps up to 2 lines;
  longer text is truncated while driving, shown in full only when parked).
- The library sets no character counts, so the 80/120-character caps are app budgets
  and live only in `bridge.py` (`CAR_PAGE_ROW_TITLE_MAX`, `CAR_PAGE_ROW_TEXT_MAX`), which
  also owns the six-row budget (`CAR_PAGE_MAX_ROWS = 6`, `CAR_PAGE_CAR_RESERVE = 3`).
  The car module only lays out the delivered rows; see the #219 section below and
  `docs/architecture.md` "Car template limits".

## CarPage rows owned by the bridge (#219, 2026-12-27)

- `bridge.py` is the single owner of the car page limits: `CAR_PAGE_MAX_ROWS = 6`
  (ListTemplate default), `CAR_PAGE_ROW_TITLE_MAX = 80`, `CAR_PAGE_ROW_TEXT_MAX = 120`,
  and it reserves `CAR_PAGE_CAR_RESERVE = 3` rows (up to two status rows plus one
  interaction-error row) before planning microphone/input rows, page content and the
  phone-hint row. `lavish_html_to_car_page` and `apply_car_page_interaction` return a
  final `rows` list (`title`, optional `text`, `action`/`element`/`option`, `enabled`,
  `image`, `mic`); truncation and row selection happen only there and are tested in
  `tests/test_project.py`. The car sends its local input values and radio selections as
  `inputs`/`radios` on `POST /sessions/<id>/car-page` refreshes and page interactions;
  the bridge overlays them on fresh HTML before recomputing `rows`, so delivered rows
  stay in sync with the merged form state without car-side truncation.
- `CarPageTemplate.kt` has no title/text truncation constants or `carRowText`;
  `CAR_PAGE_CONTENT_RESERVE`, `CAR_PAGE_MAX_ROWS`, `CAR_PAGE_ROW_TITLE_MAX` and
  `CAR_PAGE_ROW_TEXT_MAX` are gone from the car module. The template maps the delivered
  rows to Car `Row`s, wires `select`/`button`/`input`/`speak` actions and `mic`, and
  prepends status/error rows. `CarPageTemplateTest` covers layout only. Other car
  templates (Add Existing, Model Picker, Chat) also stopped local title/text truncation;
  the host wraps and truncates visually.
- Pane/List selection still uses the non-interactive delivered rows plus status rows;
  a single-input page's `Speak answer` row is delivered by the bridge with `mic: true`.

## Optimistic sent messages (#202, 2026-12-27)

- `Message` carries `id` (bridge message id when provided), `state: MessageState?`
  (`Sending`, `Queued`, `Delivered`, `Failed`), `localId` for the optimistic copy and
  `provisional` for a sent user message whose response time may change once history
  reconciles it. `ChatState.sendTurn` appends a `Sending` user bubble before calling the
  bridge and supports concurrent sends (#227): each send has a sequence number and
  `localId = "local-<seq>"`, sends complete in send order via `completeSend`, and a 409
  is retried up to 20 times. The `BridgeClient.say` / `sendReply` `onAccepted` callback
  reports the stored user message from the bridge response and moves the bubble to
  `Queued`; success replaces it in place with the stored turn (`Delivered`, with
  `provisional = true` on the user message so a changed history time still matches), an
  unaccepted failure keeps it marked `Failed` while the screen restores the text through
  `restoreFailedSend`, and a failure after acceptance keeps the `Queued` bubble and does
  not restore the composer. A cancelled inbox prompt removes its optimistic bubble.
  `HttpBridgeClient` calls `onAccepted` after `POST /sessions/<id>/say` (both 200 and
  202) and parses optional `id` on history/reply messages.
- History merge and reconciliation share one identity helper, `sameMessage` in
  `HistorySync.kt`: both bridge `id`s decide when both sides carry one; a missing id
  (older cache or bridge response) falls back to role/time with user text equality,
  assistant text may be replaced, a `provisional` sent user message matches its stored
  copy once its time arrives, and `continuation` matches a growing answer.
  `mergeChatMessages`/`mergeOlderMessages`/`splitOlderMessages`/`dropDuplicates` and
  `ChatState.remainingOptimistic` use it. `appendSent` replaces a copy in place (never
  moving it to the end, so a concurrent refresh cannot reorder confirmed history): by
  bridge id when the reply carries one, otherwise only a copy that was not in the
  pre-send baseline (a concurrent history refresh), so repeated identical turns with a
  reused timestamp append as separate turns instead of overwriting the older one.
  Appending uses `matchesSentMessage` (id, provisional copy, exact repeat, or assistant
  text continuation), not plain `sameMessage`: two assistant answers that share a
  timestamp but have unrelated text are distinct turns and must both stay visible.
  `messageKey` remains the id-or-`role|time` persistence key. `Message.id` and
  `Message.provisional` are carried by `BridgeProtocolCodec` cache encode/decode and
  `Message.id` by the `history_window.json` fixture; the bridge emits the opencode
  message id on history turns and on the `say` user object (including pending turn
  polls).
- On reload `ChatState` reconciles optimistic bubbles against incoming history, drops a
  matched optimistic copy (history authoritative), drops failed unaccepted sends, and
  keeps still-pending sends. A `Sending` bubble without an accepted id/time matches an
  incoming user message at or after the confirmed history time that is not already in
  the confirmed list: first by trimmed text, then the remaining newer candidates one by
  one (the bridge may store a different text such as a voice transcript). The time is
  `>=` (not `>`) because the bridge can reuse timestamps across turns; incoming
  candidates are consumed one per bubble so concurrent sends do not collapse into one.
  An optimistic bubble is trimmed while the unchanged raw text still goes to `say`; the
  `Accepted` update copies `accepted.text`/id/time. Starting a new send drops earlier
  failed bubbles so a retry leaves one copy. `loadOlder` reconciles optimistic bubbles
  the same way, matching against the page's incoming messages (`older`+`newer`) and the
  pre-merge confirmed list, not the merged list (otherwise a stored copy in the newer
  tail hides the still-`Sending` bubble and duplicates it). Cache writes exclude
  optimistic copies. `AeChatScreen` renders one state marker on each user bubble
  (`Sending`/`Queued`/`Delivered`/`Failed`, test tags `message_state_<state>`), with
  history bubbles shown as `Delivered`. Car chat and history map messages through
  `chatMessages(state, includePartial = false)` and prefix each user bubble with its
  state (`messageStateMarker` in `CarMessaging.kt`).
- `ChatState` serializes every synchronous state transition under a reentrant lock
  (`withStateLock` expect/actual in `Lock.kt` / `Lock.jvm.kt`), because concurrent sends
  can resume on different threads: in the Compose E2E run `completeSend` iterated
  `sendCompletions.keys` while another send inserted into the map, throwing
  `ConcurrentModificationException`. The lock also covers `activeSends`, `cancelled*`,
  `sendSeqCounter`, `messages`/`pending`/preview updates and the listener list. Nothing
  suspends inside the lock; bridge calls stay on `ioDispatcher`, and `saveCache`
  snapshots the cache under the lock before writing on `ioDispatcher`. `fetchUpdate` /
  `fetchOlder` take the cursor/hash captured under the lock instead of reading fields on
  the IO thread.
- Tests: shared `ChatStateTest` covers the sending → queued → delivered transitions,
  reload reconciliation without duplicates, a stripped stored text while queued,
  keeping a sending bubble next to an older identical text, a reload during an
  in-flight voice send before acceptance when the bridge stored different text,
  reconciling `loadOlder` against the newer page and during an in-flight send before
  acceptance, an accepted send whose bubble was reconciled by a reload before the poll
  failure (still returns handled, no composer restore), repeated identical sends with
  reused timestamps keeping both turns, retrying after a failed send, dropping an
  unaccepted failed bubble, the #227 concurrent-send, inbox-cancel, 409-retry and
  provisional-history cases, and multi-threaded concurrent send completions on
  `Dispatchers.Default` (`concurrentSendsCompletingOnSeveralThreadsKeepEveryBubbleAndAnswer`);
  `ChatCacheTest` covers bridge-id merge and no-id cache
  migration to id-bearing incoming; `PhoneChatUiTest` covers delivered/failed markers;
  car `ChatTemplateTest` covers the four states in chat and history rows;
  `PhoneE2ETest` asserts the state tags around a gated send; that test releases the
  fake bridge's gate while the chat is still open so the delivered transition is
  observed before navigating away (leaving the screen cancels its in-flight send jobs),
  and the fake keeps the inbox rows after the say so the history reopen check still sees
  the pending list. The chat `LazyColumn` carries the test tag `chat_list`: with the
  keyboard open and three pending rows the viewport fits only the answer bubble with its
  page button, so the virtualized list drops the older user bubbles from the semantics
  tree; the E2E scrolls `chat_list` to `message_state_delivered` before asserting it.
