# Research: what does Android Auto allow at all (#156)

Stand 2026-12-21. Sources: AndroidX Car App Library 1.7.0 sources and AAR, primary
developer.android.com docs, the repo's car code and E2E scripts. Unconfirmed items are
marked **unverified**.

## Bottom line

Most of what the owner sees is the host, not a missing feature in the app. A MESSAGING app
gets template screens plus host-rendered notifications and voice. There is no chat
transcript widget, no reply text box, no scroll-back history and no session overview
beyond what a template list renders. Some reported gaps are also app choices that hit or
could hit host limits: `ListTemplate` items past the host limit are ignored, the session
list mixes rows and conversation items in a selectable list, session-list
`ConversationItem`s carry no-op callbacks, and notifications exist only after a user
send.

## Templates in 1.7.0 and what MESSAGING can use

The library manifest merges only `CarAppPermissionActivity` and
`CarAppNotificationBroadcastReceiver`; there is no `CarAppActivity` in
`androidx.car.app:app:1.7.0`. Car API level of the artifact is 8.

| Template | Version marker | MESSAGING / API 7 | Notes |
|---|---|---|---|
| `ListTemplate` | none; `Header` overload API 7 | Yes | Holds `Row` and `ConversationItem` (`RowListConstraints`) |
| `SectionedItemTemplate` | `@ExperimentalCarApi`, API 8 host | **No at host API 7** | Release notes: accessible for API 8 and above; only `RowSection`/`GridSection` |
| `SearchTemplate` | none | Yes | Search field + result `ItemList`, `SearchCallback` |
| `PaneTemplate` | none | Yes | Rows + up to 2 body actions + optional image (API 4) |
| `GridTemplate` | none (`addAction` API 7 experimental) | Yes | Only `GridItem`; `Badge` is API 7 |
| `TabTemplate` | `@RequiresCarApi(6)` | Yes (host ≥ 6) | 2-4 tabs; content allows List/Pane/Grid/Message/Search (API 6), + Navigation (API 7), + SectionedItem (API 8) |
| `MessageTemplate` | none (`setLoading` API 2, `Header` API 7) | Yes | One non-empty message, max 2 body actions |
| `LongMessageTemplate` | `@RequiresCarApi(2)` | Yes | Body only shown/usable parked; actions must be `ParkedOnlyOnClickListener` |
| `SignInTemplate` | `@RequiresCarApi(2)` | Yes | Parked-only body; `InputSignInMethod` uses `InputCallback`; provider actions parked-only |
| `NavigationTemplate` | requires `NAVIGATION_TEMPLATES` + NAVIGATION category | **No** | Build throws without action strip; nav constraints max 4 actions/1 primary |
| `PlaceListMapTemplate` | some setters API 5; requires `MAP_TEMPLATES` + POI category | **No** | Uses map permission |

General-purpose templates (usable by all categories) are List, Grid, Sectioned Item,
Pane, Message/Long Message, Search, Sign-in, Tab; Navigation/Place List/Map/Media are
special-purpose for their categories. The library does not check the declared category at
runtime; the only manifest-permission gates are `NAVIGATION_TEMPLATES`, `MAP_TEMPLATES`,
`ACCESS_SURFACE`, and requesting a permission outside the app's categories may be
rejected by Play review.

Every car screen in the app is a `ListTemplate` (`SessionsScreen.kt`, `ChatTemplate.kt`,
`DecisionTemplate.kt`, `SessionListTemplate.kt`). No `SectionedItemTemplate`,
`SearchTemplate`, `InputCallback`, `Toggle` or `ConstraintManager` call exists in
`car/src/main/kotlin`.

## Limits the host enforces

- `ConstraintManager.getContentLimit(int)`: `CONTENT_LIMIT_TYPE_LIST=0`, `GRID=1`,
  `PLACE_LIST=2`, `ROUTE_LIST=3`, `PANE=4`; host-set and not modifiable by apps; library
  fallback resources are list 6, grid 6, pane 4, place list 6, route list 3.
  `isAppDrivenRefreshEnabled()` is API 6, default false. `ListTemplate.build()` docs: the
  host ignores any items over that limit.
- `ListTemplate` hard caps: `MAX_ALLOWED_ITEMS = 100`, `MAX_MESSAGES_PER_CONVERSATION = 10`
  (binder guard). Each `ConversationItem` costs 1 + one per message; truncation drops
  oldest messages first. `build()` throws when loading XOR list, empty section headers,
  selectable list mixed with other lists, visibility listener on a sectioned list.
- Rows: list rows allow image, toggle, click, max 2 text lines (`addText` beyond 2
  throws), no actions in `ROW_CONSTRAINTS_SIMPLE`; `Row.addAction` validates
  `ACTIONS_CONSTRAINTS_ROW` = max 2 actions, max 2 titles, 1 primary (row with 2 actions
  "from Car API 8 onwards"). Pane rows allow toggle/image/2 text lines, no click listener,
  max 2 actions. `ConversationItem` allows 1 action, custom only, icon required.
- Header/actions: start header action only `Action.APP_ICON` or `Action.BACK`, max 1,
  icon-only, no click (`ACTIONS_CONSTRAINTS_HEADER`); `Header.build()` throws if neither
  title nor start action. `ActionStrip` supports 2 actions, max 1 titled. `Header.Builder
  .addEndHeaderAction` does not count-check in library code (host behavior for >2 end
  actions unverified); the app adds exactly two end-header icons (bridge and VPN).
- Body/template actions: max 2 actions, 1 primary, 2 titled; FABs max 2, custom or
  `TYPE_COMPOSE_MESSAGE`, icon + background color required.
- Text: no character-count limit in `CarText`/`Row`/`Header`; span types are constrained
  (`CarTextConstraints`). Design says row titles up to 2 lines and secondary text is
  truncated to 2 lines while driving, longer while parked.
- Screens/templates: max 5 templates per task; the 5th must be a terminal type, otherwise
  the host shows an error and closes the app (`Screen.onGetTemplate` javadoc). 1.7.0
  source lists Navigation/Pane/Message; current docs add MediaPlayback/SignIn/LongMessage,
  and `LongMessageTemplate`/`SignInTemplate` say their body does not count against quota.
  Refresh, back-pop, notification/launcher launch reset or refund the quota.
- Refresh: app calls `invalidate()`; the host throttles and may drop intermediate
  templates. `ListTemplate` counts as refresh if previous was loading, or title +
  `ItemList` structure (sections, row count, row titles) unchanged; toggle rows may change
  title. `SearchTemplate`/`NavigationTemplate`: any content change. `OnContentRefreshListener`
  exists only on `PlaceListMapTemplate`/`PlaceListNavigationTemplate` (API 5), not on
  `ListTemplate`.

## Interaction surfaces actually available

- Row click (`Row.setOnClickListener`), row toggle, row metadata/numeric decoration,
  `setEnabled`, image, title + up to 2 texts. Toggle row must not have click, actions or
  decoration.
- Whole-list selection: `ItemList.setOnSelectedListener` makes the list selectable (host
  may render radio buttons or highlight). Cannot mix a selectable list with other
  sectioned lists; a row with a click listener plus a selectable listener is rejected.
- `SearchTemplate` text field: `SearchCallback.onSearchTextChanged/onSearchSubmitted`;
  host may batch keystrokes. Keyboard only while parked; speech-to-text while driving.
- `InputCallback` (`onInputTextChanged/onInputSubmitted`): only used by
  `InputSignInMethod` in `SignInTemplate` in 1.7.0.
- `ConversationItem` + `ConversationCallback`: host adds play-aloud, mark-as-read and
  reply actions; app receives `onTextReply(String)` and `onMarkAsRead()`. No text field
  or transcript view is exposed.
- `ParkedOnlyOnClickListener`: host blocks execution when not parked and shows a
  parked-only message; required on LongMessage/SignIn actions.
- `Badge`: `GridItem` only, API 7; `Row.setNumericDecoration` is the list equivalent.
- `ActionStrip`/FAB actions, `Action` standard types BACK/APP_ICON/PAN/COMPOSE_MESSAGE.

## Host versus app

- Back: app sets `Action.BACK`/pushes/pops `Screen`; host renders the button/hardware back
  and pops automatically; default `OnBackPressedDispatcher` fallback is `ScreenManager.pop()`.
  The app may override via `OnBackPressedCallback`.
- Voice/TTS: host owns capture, transcription, read-aloud (Gemini/Google Assistant for
  ConversationItem; speech-to-text for SearchTemplate). The app only gets final strings.
- Layout/scroll/truncation: host renders all models, picks text variants, truncates row
  text, ignores excess items, decides selectable-list visuals, controls scrolling and
  reports visible index range via `OnItemVisibilityChangedListener`, shows the loading
  indicator, enforces quota and parked-only checks, may replace non-contrast colors.
- Refresh: app only supplies templates on `onGetTemplate()`; host decides when to call and
  what counts as a refresh.

## Category, policy, parked vs driving

- MESSAGING is `@ExperimentalCarApi` in 1.7.0 and defined as "send and receive short-form
  chat messages (IM/SMS)".
- Templated messaging is beta and may only be published to internal and closed testing
  tracks; open testing/production submissions are rejected. Only Android Auto (not AAOS)
  supports templated messaging.
- Required messaging integration: all templated messaging apps must also extend
  `MessagingStyle` notifications with reply and mark-as-read actions; quality criteria
  MF-1..MF-5 and TMF-1 (short-form, peer-to-peer messaging service, conversations,
  accurate self, send button per conversation, refresh on send/receive). A generic
  agent/LLM session app is a review risk against MF-4/MF-5/TMF-1; the actual Play review
  outcome is unverified.
- Another category or a second activity does not grant more car UI. Multiple categories
  are allowed only when the app genuinely does both. Parked app activities on Android Auto
  are Games only (`CAR_LAUNCHER`, Android 15+, while parked). `CarContext.startCarApp`
  only accepts `ACTION_NAVIGATE`, dial intents or an intent to the app's own
  `CarAppService` (otherwise `SecurityException`). Quality PC-1 forbids features outside
  permitted categories.
- Parked/driving: Search keyboard parked-only; LongMessage/SignIn body parked-only;
  `ParkedOnlyOnClickListener`; list secondary text 2 lines driving versus longer parked;
  MESSAGING runs while driving and parked.
- Distribution: "Allow unknown sources ... doesn't apply to apps built using the Android
  for Cars App Library"; internal App Sharing / internal test track are the documented
  routes (already recorded in `docs/decisions.md` E10).

## Outside templates

- Notifications: `MessagingStyle` notifications consumed by Android Auto are the main
  non-template surface. Library extras: `CarAppExtender`, `CarNotificationManager`,
  `CarPendingIntent`, broadcast receiver. Conflict: `CarAppExtender` javadoc says
  notifications only show up in the car screen when extended, while the messaging guide
  uses plain `NotificationCompat.MessagingStyle` + `NotificationManagerCompat`; the app
  does not call `setExtend`/`CarNotificationManager`. Whether AA 18.2 needs the extender
  for MessagingStyle is unverified.
- `MessagingServiceConstants.ACTION_HANDLE_CAR_MESSAGING` (experimental) marks an app as
  the built-in in-car messaging experience; the app does not declare it.
- Other non-UI APIs: `CarConnection`, `CarHardwareManager` (API 3), `CarAudioRecord`
  (API 5), `SuggestionManager` (API 5), `NavigationManager`, `MediaPlaybackManager`/
  `MediaPlaybackTemplate` (API 8). `CarAppActivity` is not in the app AAR.

## Pinned E2E host

- Installs Android Auto 18.2.6646 x86_64 splits from APKMirror plus the debug APK on a
  Pixel 6 API 35 `google_apis_playstore` emulator; runs the DHU headless under Xvfb with
  `default_720p.ini`, port 5277.
- Provisions AA via UI automation: developer mode, Unknown sources toggle, Start head
  unit server, notification-listener grant, onboarding, then taps the launcher tile
  (389,100) after the nine-dot button (40,678).
- Asserts only `GET /sessions?limit=10&history=5` against `car-fake-bridge.py`. It never
  opens a session, invokes voice, sends a reply, or exercises a notification, decision
  card, keyboard or delete. The fake bridge has no `/say` or `/card`.
- Because the debug APK is installed, `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` is active
  (release uses `hosts_allowlist_sample`). Whether the debug tile actually appears despite
  "unknown sources doesn't apply" is unverified in the repo.

## Concrete app-level mismatches worth fixing regardless of platform limits

1. Sessions cut off by host limit: `SessionsScreen.reload()` asks for `limit = 10`
   sessions; the template adds status rows + `New session` + N `ConversationItem`s;
   `ConstraintManager` is never consulted and the default `content_limit_list` is 6;
   items over the host limit are ignored.
2. The session list is a selectable list: `setOnSelectedListener` marks it selectable;
   the host may render radio buttons/highlight, and design says selectable rows must not
   be mixed with other row kinds / all rows need radio states. It contains Rows and
   ConversationItems together.
3. No-op reply on session rows: each session `ConversationItem` uses
   `noOpConversationCallback`, while the host automatically offers play/mark-read/reply on
   every ConversationItem.
4. Chat history is structurally limited: one `ConversationItem` with `CHAT_TURNS = 10`
   messages; `ListTemplate` truncates to 10 messages per conversation dropping oldest; no
   template surface scrolls older messages; session previews use 5 messages.
5. No free text in the messaging UI: reply is only host voice/assistant `onTextReply`; the
   only text field templates are Search (parked keyboard) and SignIn input, neither a
   conversation reply box. "No free text" is the platform, not a regression.
6. Notifications only fire after a user send, not for agent-initiated answers, and need
   phone notification permission.
7. Template quota risk: session list structure changes on load/error/status/delete/create/
   reload count against the 5-template quota unless they match the refresh rules; the app
   does not manage quota. Whether the real flows hit the 5-step error is unverified.

## Unverified

Exact Android Auto 18.2 host content limits (`getContentLimit` values), its Car API
level, per-header-action max above 2, whether AA 18.2 requires `CarAppExtender` for
MessagingStyle, exact behavior of `ConversationItem` in a selectable list or
`SearchTemplate` with non-Row items, voice utterance length limits, and whether the E2E
job actually lists the debug APK.
