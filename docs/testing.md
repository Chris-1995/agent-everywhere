# Phone testing

The phone UI is tested on a real phone and on an Android emulator with the same
instrumented suite. Both use the real `MainActivity`, the real `HttpBridgeClient` and a
local HTTP fake bridge, so no live opencode session or tailnet bridge is touched.

## Instrumented E2E suite

- Source: `app/src/androidTest/kotlin/de/hohlbein/agenteverywhere/`.
- `FakeBridgeServer` listens on `127.0.0.1` and implements the bridge calls used by the
  phone: sessions, history, create, say, card, decision and delete; `/sessions/<id>/turn`
  answers 404 because no E2E scenario leaves a turn pending. It records every request so
  assertions can check method, path and JSON body. Waiting, failed send and streaming
  answers are covered by `commonTest/ChatControllerTest.kt`, not the E2E suite. It reads
  the shared wire fixtures `fixtures/bridge/models.json` and
  `fixtures/bridge/session-with-pages.json` through the androidTest assets (wired in
  `app/build.gradle.kts`) and encodes dynamic responses with the shared
  `BridgeProtocolCodec`.
- Debug builds accept the intent extras `bridge_url` (`MainActivity.EXTRA_BRIDGE_URL`)
  and `vpn_connected` (`MainActivity.EXTRA_VPN_CONNECTED`, to pin the VPN/bridge status
  in status-pill assertions); release builds ignore both. `app/src/debug/AndroidManifest.xml`
  allows cleartext traffic for the local debug bridge only.
- Test tags in the Compose screens keep the tests independent of text position and
  language: `sessions_header`, `sessions_reloading`, `new_session`, `add_existing`,
  `sessions_list`, `session_row_<id>`, `session_menu_<id>`, `session_remove_<id>`,
  `session_swipe_delete_<id>`, `session_page_<id>`, `delete_dialog`,
  `delete_title`, `delete_body`, `delete_cancel`, `delete_confirm`, `sessions_loading`,
  `add_existing_dialog`, `add_existing_close`, `add_existing_search`, `add_existing_list`,
  `add_existing_row_<id>`, `add_existing_loading`, `add_existing_loading_more`,
  `add_existing_empty`, `add_existing_error`,
  `battery_banner`, `battery_dialog`, `battery_title`, `battery_body`,
  `battery_later`, `battery_open_settings`,
  `status_bridge`, `status_vpn`,
  `chat_back`, `chat_input`, `chat_send`, `chat_activity`, `chat_pending`,
  `pending_row_<id>`, `pending_edit_<id>`, `pending_cancel_<id>`, `message_page_<url>`,
  `page_overlay`, `page_close`, `page_loading`, `page_error`, `page_retry`,
  `markdown_code`, `markdown_table`,
  `link_chooser`, `link_chooser_browser`, `link_chooser_in_app`, `decision_back`,
  `model_chip`, `model_picker`, `model_search`, `model_list`, `model_picker_close`,
  `decision_option_<question>_<option>`, `decision_send`, `decision_send_end`.
- Every test saves a full-screen PNG through `UiAutomation.executeShellCommand` and
  `screencap` in `/data/local/tmp/agenteverywhere-e2e`. In CI the workflow pulls the
  directory with the test XML, Gradle reports and `logcat.txt` as artifact
  `phone-e2e-results` from both success and failed runs. Artifact `phone-e2e-apks`
  carries the app and instrumentation APKs signed with the fixed key when repository
  secrets are available.
- Tests launch the real activity with `ActivityScenario`; notification-style extras and
  later `onNewIntent` delivery use the same activity-task flags as the notification
  intent. This keeps Compose recomposition on the Android main looper. A launch or
  `onNewIntent` briefly detaches the Compose hierarchy while the activity pauses and
  resumes, so the wait helpers treat Compose's `No compose hierarchies found`
  `IllegalStateException` as "not there yet" and retry until the 15 s timeout instead of
  failing the test. Waiting for a tag or text after an intent must always go through
  `waitForTag`/`waitForText`/`hasTag`/`hasText`, not a bare `fetchSemanticsNodes()` call.
- The Add Existing reopen in `addExisting_searchesAddsOpensChat_andShowsLavishPageIndicator`
  retries the step instead of just waiting longer. In run 51347602803 the app drew no
  frame for about 15 s after the second dialog opened (the IME inset animations were only
  force-finished at 36.876 s and 38.362 s, and a launcher frame completed at 43.556 s
  after 14.9 s), so the 15 s wait expired without a single dialog frame. The IME had
  already hidden at 27.925 s, before the dialog opened at 28.069 s, and the fake bridge
  runs on loopback in the same process, so neither a stale search text nor a keyboard
  transition is the cause; the dialog state is recreated on every open. The helper now
  waits for a rendered load state (row, error, empty, or loaded list), reopens the dialog
  once when nothing rendered, and fails with the dialog state and search text when the
  second wait misses too. A dialog that rendered without the expected row is not
  retried, it fails immediately.
- Answer notifications are high importance; their heads-up pins for about 5.7 s and
  when it unpins SystemUI hides the current IME, which interrupted a Send tap in the
  following test. `PhoneE2ETest` cancels all notifications in `setUp` and `tearDown`.
  Focusing the field opens the keyboard and `safeDrawing` moves the composer above it
  only after the IME inset reaches Compose; `clickChatSend` waits for the send button to
  sit in the upper 75 % of the root and hold still before tapping, because a tap at the
  old bottom position lands on the keyboard or gesture bar and the message is never sent.
- `.github/scripts/emulator-e2e.sh` sets `hide_error_dialogs 1` before the suite. A
  Pixel Launcher ANR dialog takes window focus, and Android denies clipboard reads to an
  unfocused app, which otherwise breaks the composer paste semantics action. Compose
  marks indeterminate spinners with `ProgressBarRangeInfo.Indeterminate` (current `0f`,
  range `0f..0f`), not `NaN`; the idle pull-to-refresh arrow is a determinate `0f..1f`
  progress node.

Cases in `PhoneE2ETest`:

| Test | Flow |
|---|---|
| `sessionList_opensChat_andSendsReply` | Session list with kind icon and preview, open chat, send a reply, assert the bridge receives the exact text and shows the answer |
| `initialLoad_showsOneSpinner_andKeepsHeader` | Delayed first list response shows exactly one indeterminate spinner, no `sessions_reloading` row, and keeps the `Sessions` header and the `VPN offline` status pill visible |
| `pullToRefresh_showsContentIndicatorOnlyDuringGesture` | A swipe-down gesture triggers a second `GET /sessions` and shows the `sessions_reloading` content row and one indeterminate spinner until the response arrives |
| `chat_composer_pastesShortAndLongMultilineText_atCursor` | Short and long multi-line text in the composer stays visible, keeps the cursor after the inserted text (including an insertion in the middle) and enables Send |
| `markdown_rendersFormatted_inPreviewAndChat` | Markdown headings, lists, quotes, fenced code with Copy, a wrapping horizontally scrolling table and links render formatted in the list preview and chat; tapping a link opens the chooser and "Open in app" opens the in-app page overlay |
| `chat_sendsWhileTurnRuns_andPendingListKeepsEditAndCancel` | Five sends stay in flight while the composer stays enabled and no 409 row appears, optimistic bubbles show `Sending` and become `Delivered`; the pending list shows each inbox item, Cancel drops a row, Edit drops a row and restores its text, and leaving the chat and coming back keeps the remaining list |
| `chat_failedSendShowsFailedStateAndRestoresTheText` | A 503 send shows the error row, marks the optimistic user bubble `Failed` and puts the text back into the composer |
| `decision_selectsAnswers_andEndsCard` | Select and send an option, select a second one, send and end, assert posted question/option/end flags and closed UI |
| `removeFromList_asksFirst_andRemovesOnlyLocalEntry` | Open the Remove from list dialog, check its token shape and padding, text wrapping and action separation, cancel (keeps the row, no DELETE) and confirm (removes only the local entry, server session stays, no DELETE request) |
| `removedSessionStaysGoneAfterReload_andServerKeepsIt` | Confirm local removal, return from a chat to reload the list while the server still lists the session: the row stays gone, the server keeps it and no DELETE is sent |
| `pullDown_refreshesAndShowsTheContentIndicator` | An explicit pull shows the `sessions_reloading` content row while the list fetch is gated, loads the new row, clears the row, and a second fast pull finishes without leaving it visible |
| `deleteDialog_fitsLargerAccessibilityFontScale` | Remove-from-list dialog at a 1.5x system font scale: title and body wrap inside the surface padding, both actions stay visible, and the previous scale is restored and verified |
| `emptyList_createsPhoneSession_andOpensChat` | A fresh install's empty local list shows `+ New Session` without creating automatically; tapping it posts a phone session with blank title, opens its chat without a placeholder title, then shows the content title after the first message |
| `addExisting_showsFixtureSessionFromSharedFixtures` | A fresh install's Add Existing lists the session from `fixtures/bridge/session-with-pages.json` (id, title and first message read from the androidTest asset), opens its chat and loads the fixture history, so a fixture change shows up without touching the fake |
| `listFailure_showsError_andRetryLoadsSessions` | First list call fails with 503, error and Retry appear, retry loads sessions |
| `reload_usesContentIndicator_andKeepsStatusPillDistinct` | A held list reload shows the in-content `Reloading sessions` row below the header and above `+ New Session`; exactly one progress indicator sits between them and intersects neither, alongside the amber `Bridge checking` pill |
| `bridgeOffline_showsOfflinePillWithoutReloadIndicator` | A stopped bridge with an empty local list shows the `Bridge offline` pill, the empty list with disabled `+ New Session` and `Add Existing` and Retry without any reload indicator |
| `addExisting_searchesAddsOpensChat_andShowsLavishPageIndicator` | Add Existing lists server sessions newest first with preview and time, filters by title, adds and opens a chat, and a session with a Lavish page shows the list indicator |
| `lavishMessageButtons_openPopupAndDisableOffline` | An agent message with two Lavish URLs shows stacked page buttons, tapping one opens the fullscreen page overlay and Close returns to the chat; with the VPN offline the buttons are disabled |
| `swipeRevealsDelete_andConfirmsOnlyLocalRemoval` | Swiping a row left reveals the red Delete action; tapping it opens the Remove from list dialog and confirming removes only the local entry without a DELETE request |
| `statusIcons_stayVisibleWithSuccessTone_onListChatAndDecision` | Connected session list, chat and decision screens show both status icons without state labels and capture screenshots |
| `statusIcons_stayVisibleInPlace_duringCheckingAndOfflineOnChatAndDecision` | Gated history and card requests show `Bridge checking` on chat and decision, then connected and offline, with both icons visible and the same icon bounds in every state |
| `notificationIntent_opensChat_andNewIntentSwitchesToDecision` | Notification-style extras open chat directly; a later intent switches to a decision |
| `watchService_showsStandingNotification_withStopAction` | Launching the app shows the standing watch notification with its Stop action; sending Stop removes it |
| `backgroundAnswerWatch_postsOneMessagingCard_andDoesNotRepeatIt` | The background answer watch seeds on its first poll, then an answer appended on the bridge posts one `MessagingStyle` card with the answer text, a reply action, a content intent that opens the session (`FLAG_ONLY_ALERT_ONCE`); an unchanged poll posts nothing, and an answer whose chat is open uses the quiet channel |
| `answerNotification_onePerSession_keepsTheText_andStopsWhileItsChatIsOpen` | Two answers for one session stay one lock-screen-public card with the session title and plain-text answer, re-alert and carry a reply input; opening the chat cancels it and suppresses the next answer, closing the chat posts again |
| `sessionLoadTiming_comparesLegacySerialWithAggregate` | Compares legacy serial list/history with the aggregate load and records emulator/phone timings to `session-load-timings.txt` |
| `chatReopensFromCache_andFetchesOnlyNewTailAfterHashCheck` | Reopen a cached chat: cached messages show immediately, a matching hash makes no history call, and a new answer fetches only the tail without duplicates |
| `cachedLongChat_reopensAtNewestMessage_andShowsNewTail` | A long cached chat (more messages than fit on screen) reopens scrolled to the newest message and appends a new tail visibly without duplicates |
| `slowHistory_showsHeaderAndRowsBeforePreviews` | With history requests blocked the header and rows show `No messages yet`, then the preview fills in when history returns |

The remove-from-list dialog checks assert the shape and spacing tokens from the design system
(`AeDeleteDialogStyle.shape`, `aeShapes().extraLarge`, and the dialog's `Space6` padding,
`Space4` inset and `Space3` button gap) directly, measure title, body and action bounds
against the dialog Surface (not the outer window padding), and check that the text layout
contains every character within its node without ellipsis, clipping or visual overflow.
The large-font test writes `settings put system font_scale 1.5`, reads it back to confirm the
write, and reports a failed restore instead of swallowing it.

The composer test sets the Android clipboard and triggers `SemanticsActions.PasteText`, then
checks the text and `SemanticsProperties.TextSelectionRange`; it waits for the activity window
to have focus because Android 10+ denies clipboard reads without input focus, and
`.github/scripts/emulator-e2e.sh` hides error dialogs and closes the boot-time launcher ANR
dialog that would otherwise hold focus. The IME's own paste gesture is still checked on the
emulator or a phone:

1. Open a chat, copy a short word and paste it into the empty composer. The word is shown and the
   cursor sits after it, with Send enabled.
2. Select or clear the short word, copy a long multi-line text (more than four lines) and paste it
   into the composer. The field grows to four lines, scrolls so the end of the pasted text and the
   cursor after it are visible, and Send stays enabled.
3. Move the cursor into the existing text and paste again. The text is inserted at the cursor and
   the cursor ends after the inserted text.

Run on a connected, unlocked phone or emulator with Android SDK and Gradle:

```bash
gradle :app:connectedDebugAndroidTest --no-daemon
```

The Pi cannot build Android (no Android SDK/Gradle, 4 GB RAM, issue #6); the build and
both phone paths run on GitHub Actions.

## CI gate

`.github/workflows/android.yml` has two jobs:

- `debug` builds the signed debug APK and runs shared and car unit tests.
- `emulator-e2e` depends on `debug`, enables KVM, starts a Pixel 6 with API 35 and runs
  `gradle :app:connectedDebugAndroidTest --no-daemon`. It uploads screenshots, test XML,
  reports and logcat as `phone-e2e-results`, plus both APKs as `phone-e2e-apks`. The job is
  required on the `main` branch protection so a phone E2E failure blocks merging.
- Both jobs use the fixed keystore when secrets are available; forks fall back to the
  default debug key for both APKs so instrumentation still matches. `gradle.properties`
  sets `android.injected.testOnly=false`, so the test APK also installs over ADB on
  MIUI/HyperOS, which rejects test-only packages.

A physical phone is still useful for MIUI/OEM behavior, real input methods, real VPN and
notifications. The suite is the same; only the target device changes.

## Manual phone pass, 2026-12-19

Device: Xiaomi Poco F5 Pro (`23013PC75G`), Android 15 (API 35), 1440x3200 at 560 dpi,
dark system theme, USB debugging. Build: latest `main`, `56fb13c`, version 0.1.0.

The installed APK was first one build behind `main` (it did not contain the
notification-intent handling from #52). Installing the current signed debug APK fixed
that first; stale local installs are a delivery issue, not an app defect.

Checked manually:

- session list loading, row previews and kind icons;
- opening a chat and returning;
- decision card rendering, selecting and sending an option;
- remove-from-list confirmation with Cancel and Remove;
- status bar, keyboard/IME and dark-theme rendering in those states.

Findings from that pass:

| ID | Severity | Status | Finding |
|---|---|---|---|
| P1 | High | Fixed on this branch | The app drew under the status bar (`Sessions` at y=56, `Bridge checking` pill at y=70, decision `Back` at y=84; upper taps hit the status bar). `enableEdgeToEdge` plus `WindowInsets.safeDrawing` on the list, chat and decision screens now reserve the status/nav bars. |
| P1 | High | Fixed on this branch | Opening a chat auto-focused the composer and the keyboard panned the window: header and history moved off-screen (semantics bounds `[0,0][0,0]`) and left a blank area. The activity now uses `adjustResize`, the chat applies `safeDrawing` including IME insets, and the emulator test asserts a sent message stays visible while the keyboard is open. |
| P2 | Medium | Fixed on this branch | In the dark theme the navigation bar stayed light grey with a dark gesture pill. `enableEdgeToEdge` uses transparent system bars with icon appearance derived from the system dark-mode setting; the screens draw their surface behind the bars. |
| P2 | Medium | Fixed on this branch | Session previews and chat messages showed raw Markdown: `[PR #65](https://github.com/...)`, backticks around `main` and code paths. The shared custom renderer now renders Markdown in previews (inline formatting on one line for ellipsis) and chat messages, and only notifications stay plain text (`markdownToPlainText`). |
| P2 | Medium | Fixed on this branch, [#69](https://github.com/Chris-1995/agent-everywhere/issues/69) | Cold list loading on the phone showed only a full-screen spinner, with no header or status, for about 13 seconds. `sessionsWithMessages` fetched ten sessions and their last five messages before anything was shown. `SessionsFlow` now loads the session list first (`GET /sessions?limit=10`), so the list appears after one request, then requests all previews through the single aggregate request (`GET /sessions?limit=10&history=5`, #78) instead of ten per-session `/history` calls; previews fill in when that aggregate response arrives. |
| P2 | Medium | Fixed on this branch, [#70](https://github.com/Chris-1995/agent-everywhere/issues/70) | Every session row carried a red `Delete` button that consumed horizontal space and dominated the list, truncating titles and previews. The destructive action now sits in a row overflow menu behind a muted icon; the confirmation dialog is unchanged. |
| P3 | Low | Fixed on this branch, [#71](https://github.com/Chris-1995/agent-everywhere/issues/71) | The pull-to-refresh overlay indicator overlapped the top of the `+ New Session` row while reloading, and the unlabelled `Bridge checking` status pill was easy to confuse with the reload spinner. The overlay is disabled; reloads show one `Reloading sessions` row in the content flow between the header and the list, and the checking pill carries its own `Bridge checking` label. `reload_usesContentIndicator_andKeepsStatusPillDistinct` asserts the bounds and takes reload/offline screenshots. |

The fixed layout findings are verified by the emulator screenshots and the keyboard-open
chat test; Markdown formatting and the link chooser are covered by
`markdown_rendersFormatted_inPreviewAndChat`;
the single loading indicator and distinct status pills are covered by
`reload_usesContentIndicator_andKeepsStatusPillDistinct` and
`bridgeOffline_showsOfflinePillWithoutReloadIndicator`. The physical Poco run was stopped
after MIUI blocked background activity starts; the CI emulator is the primary target.

## Session load timing (#78)

Baseline from the 2026-12-19 manual pass: about 13 s to the first useful rows on the phone
with `sessionsWithMessages(limit = 10, historyLimit = 5)`, which then made one
`GET /sessions` request and ten serial `GET /sessions/<id>/history` calls.

Bridge-side harness on the Pi (`python3 tools/session_load_timing.py`; mocked opencode
CLI latency fixed at 0.47 s per call, ten sessions, five messages each; measured
2026-12-20). The serial-histories row calls the current bridge's list first and then ten
serial `/history` calls; with blank titles the current list already derives titles
concurrently, so that row is not the old bridge's serial-title path.

| Path | Wall time |
|---|---|
| Serial histories: `GET /sessions` + 10 serial `/history` calls | 5.26 s |
| Aggregate: `GET /sessions?limit=10&history=5`, cold cache | 0.95 s |
| Aggregate: same request, warm cache | 0.48 s |
| Two-phase (phone): list + aggregate, cold cache | 1.42 s |
| Blank opencode titles (`--blank-titles`): list + 10 serial `/history` calls | 5.76 s |
| Blank opencode titles: aggregate cold cache | 1.42 s |
| Blank opencode titles: aggregate warm cache | 0.48 s |
| Blank opencode titles: two-phase cold cache | 1.92 s |

`tests/test_project.py` runs the same harness with a shorter delay and asserts the
aggregate path stays at least twice as fast as the serial-histories path, for preset and
blank titles, so the numbers can be checked without opencode running. Blank-title
derivation is also covered by a barrier test that proves the title histories are fetched
concurrently and reused on the next list load.

The phone shows rows from the list request (#69) and then fills all previews with the
single aggregate request (#78), so the ten per-session `/history` round trips are gone
while rows still appear before previews finish. The instrumented E2E test
`PhoneE2ETest.sessionLoadTiming_comparesLegacySerialWithAggregate` measures the same
app-observed paths through the real `HttpBridgeClient` and loopback HTTP fake bridge with
a 470 ms per-history delay (legacy list plus ten serial history calls, aggregate cold and
warm), then launches the real activity and records time to the first useful row and until
all ten previews are visible. It writes the measurements to logcat tag `SessionLoadTiming` (so they land in the
`logcat.txt` of the `phone-e2e-results` artifact) and appends the line to
`/data/local/tmp/agenteverywhere-e2e/session-load-timings.txt` for a manual `adb pull` on a
connected phone. The same test runs on a phone with
`gradle :app:connectedDebugAndroidTest --no-daemon`. The list is a `LazyColumn`, so the test scrolls
`sessions_list` to the last preview row instead of expecting all ten rows in the viewport.

App-client fixture on the Pi, 2026-12-20 (the real `HttpBridgeClient` against a loopback
fake bridge with the same 10 sessions and 470 ms per-history delay as the instrumented
test; three runs):

| Path | Wall time |
|---|---|
| Legacy: `GET /sessions` + 10 serial `/history` calls | 5.04-5.09 s |
| Aggregate: `GET /sessions?limit=10&history=5`, cold | 476 ms |
| Aggregate: same request, warm | 7 ms |

Against the 2026-12-19 phone baseline of about 13 s, the aggregate path removes ten serial
HTTPS round trips on the phone, not just the serial CLI calls measured here; the on-device
first-row and all-preview numbers are what the instrumented test writes to
`session-load-timings.txt`. No phone or Android emulator is attached to the Pi, so this
Pi-only run records the client fixture numbers above rather than physical phone numbers.
The E2E list tests assert that the list load sends the `limit=10` list request followed by
the aggregate `limit=10&history=5` request and no per-session `/history` request before a
chat is opened.

Emulator measurements from CI, 2026-12-20 (Pixel 6, API 35, GitHub Actions run
50628001417, 10 sessions, 470 ms per history, logcat tag `SessionLoadTiming`). These were
recorded on the single aggregate UI path before #69's list-first split was merged; the
instrumented test now measures the two-phase UI path (list request, then aggregate) into
`session-load-timings.txt` on each emulator run, and the legacy client path stays the
comparison baseline.

| Path | Wall time |
|---|---|
| Legacy client path: `GET /sessions` + 10 serial `/history` calls | 5994 ms |
| Aggregate: `GET /sessions?limit=10&history=5`, cold | 582 ms |
| Aggregate: same request, warm | 17 ms |
| UI cold: first useful row (aggregate path, real activity) | 1769 ms |
| UI cold: all ten previews visible (aggregate path, real activity) | 1904 ms |

The legacy path is measured at the client level by the instrumented test because the old
UI code is not in this branch. Its UI equivalent is derived: the legacy path fetches all
ten histories serially before it can show any row, so its time to the first useful row is
at least the 5994 ms client time, against 1769 ms for the aggregate UI path (1904 ms until
all previews). The manual phone pass measured about 13 s to the first useful rows.

## Android Auto emulator job (`car-e2e`)

`.github/workflows/android-auto.yml` is a separate workflow that runs on every push,
pull request and manual dispatch, alongside the unchanged Android/phone workflow and tests the car UI against Android Auto's Desktop Head Unit
(DHU) on a GitHub-hosted emulator. The emulator is Pixel 6, API 35,
`google_apis_playstore`, `x86_64`; the Play image is required because it carries the
privileged Android Auto stub that receives the sideloaded Android Auto app.

The job downloads the pinned Android Auto 18.2.6646 `x86_64` bundle from APKMirror at
runtime (`.github/scripts/car-fetch-android-auto.sh`, `apkmirror-dl` pinned to a commit)
because Google's APK is not in the Android SDK and is not redistributed in this
repository. It installs the SDK package `extras;google;auto` for the Linux x86_64 DHU
binary plus `libc++1` and `libc++abi1`, installs the debug app APK from artifact
`agent-everywhere-debug`, and runs `.github/scripts/android_auto_e2e.py` inside
`reactivecircus/android-emulator-runner`. The DHU starts with `-i hybrid` so touch
taps and rotary navigation both work: in the default touch-only input mode `dpad`
commands send nothing, so a list row below the fold (the paging `More` row) could not
be reached. The driver uses taps for the picker and rotary focus plus click for the
More row.

The driver provisions Android Auto through its settings UI with `uiautomator dump`:
developer mode (Version tapped ten times), Unknown sources, Start head unit server
(port 5277) and the notification listener grant. It connects the DHU headless under
Xvfb with SDL software rendering (`desktop-head-unit --headless`) through
`adb forward tcp:5277 tcp:5277` (re-asserted before each DHU attempt, after removing any
leftover `adb emu redir`), accepts the first-connect onboarding on the emulator
screen, opens the Android Auto app grid and taps Agent Everywhere (pinned Android Auto
18.2, 720p DHU layout), and asserts that the car screen requests
`GET /sessions?limit=10&history=5` from the fake bridge. Accepting onboarding can drop
the DHU connection; the driver reconnects before continuing when the DHU process exited. DHU screenshots, the emulator's
`logcat` and UI dumps are uploaded under `build/outputs/car-e2e/` as artifact
`car-e2e-results`. Right after boot the driver disables the Play Store
(`pm disable-user --user 0 com.android.vending`, `settings put global auto_update_apps 0`);
otherwise an automatic Play services update can kill the Android Auto projection process
mid-test and the DHU TLS handshake never completes.

The same run checks the background answer notification. It grants
`POST_NOTIFICATIONS` with `pm grant` (the car-only path, without opening the phone
activity), clears `answer-watch.json` with `run-as`, forces the periodic watch once with
`cmd jobscheduler run -f de.hohlbein.agenteverywhere 165` so it remembers the current
answers, posts an answer to `ses_car_1` through the fake bridge's `/say`, and forces it
again. It then saves `dumpsys notification --noredact` as `dumpsys-notification.txt`,
asserts the `MessagingStyle` extras (`android.messages`), the conversation title and the
answer text, and takes a DHU screenshot of the heads-up notification within a few
seconds of its first match; the run fails instead of accepting a frame from a later
poll iteration, after the heads-up has already faded. The reply action is
asserted on the real `Notification` object by the phone E2E test above, because the
dumpsys format does not print the action's `RemoteInput` reliably.

Debug builds take the bridge URL from the global setting `ae_debug_bridge_url`
(`DebugBridge.kt` in `shared/androidMain`); the car `SessionsScreen` uses it when the
build is debuggable and release builds always keep `DEFAULT_BRIDGE_URL`. The job points
the setting at `http://127.0.0.1:8765`, runs `.github/scripts/car-fake-bridge.py` on the
host and uses `adb reverse tcp:8765 tcp:8765`, so the car screen loads deterministic
sessions without the tailnet bridge. The car fake answers from the same shared fixtures
(`fixtures/bridge/models.json` and `fixtures/bridge/session-with-pages.json`).

Limits: the APKMirror step can break when the mirror changes or blocks requests; its
Android Auto version is pinned so the UI automation and DHU layout stay fixed. The job
accepts Android Auto's onboarding terms on the throwaway emulator only. The DHU
connection itself was the flaky part: with the QEMU console redirect (`adb emu redir`)
its TLS handshake could time out on every attempt while the head unit server listened,
because QEMU sometimes accepted the host connection without forwarding it to the guest.
The driver now forwards port 5277 through `adb forward` (through adbd, like the manual
steps) and re-asserts it before each DHU attempt. A physical phone remains the check for MIUI/HyperOS memory management, real
head units and Play signing.
