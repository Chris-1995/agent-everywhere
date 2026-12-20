# Phone testing

The phone UI is tested on a real phone and on an Android emulator with the same
instrumented suite. Both use the real `MainActivity`, the real `HttpBridgeClient` and a
local HTTP fake bridge, so no live opencode session or tailnet bridge is touched.

## Instrumented E2E suite

- Source: `app/src/androidTest/kotlin/de/hohlbein/agenteverywhere/`.
- `FakeBridgeServer` listens on `127.0.0.1` and implements the bridge calls used by the
  phone: sessions, history, create, say, card, decision and delete. It records every
  request so assertions can check method, path and JSON body.
- Debug builds accept the intent extras `bridge_url` (`MainActivity.EXTRA_BRIDGE_URL`)
  and `vpn_connected` (`MainActivity.EXTRA_VPN_CONNECTED`, to pin the VPN/bridge status
  in status-pill assertions); release builds ignore both. `app/src/debug/AndroidManifest.xml`
  allows cleartext traffic for the local debug bridge only.
- Test tags in the Compose screens keep the tests independent of text position and
  language: `sessions_header`, `sessions_reloading`, `new_session`, `sessions_list`,
  `session_row_<id>`, `session_menu_<id>`, `session_delete_<id>`,
  `session_deleting_<id>`, `delete_dialog`, `delete_title`, `delete_body`,
  `delete_cancel`, `delete_confirm`, `sessions_loading`, `status_bridge`, `status_vpn`,
  `chat_back`, `chat_input`, `chat_send`, `decision_back`, `decision_option_<question>_<option>`,
  `decision_send`, `decision_send_end`.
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
| `markdown_rendersAsPlainText_inPreviewAndChat` | Markdown links, code spans and long text render as plain text in the list preview and chat bubble without raw markers |
| `chat_showsWaiting_andSendFailureKeepsText` | Pending answer shows waiting state; an HTTP 503 restores the failed draft and shows the error |
| `decision_selectsAnswers_andEndsCard` | Select and send an option, select a second one, send and end, assert posted question/option/end flags and closed UI |
| `delete_asksFirst_andRemovesOnlyConfirmedSession` | Open the delete dialog, check its token shape and padding, text wrapping and action separation, cancel (keeps the row, no DELETE) and confirm (removes only that session, sends DELETE) |
| `delete_showsDeletingRow_andReloadUsesTheContentRow` | Gate the delete and the reload with fake-bridge latches: the affected row shows `Deleting…` while no reload row is visible, the post-delete reload shows the `sessions_reloading` content row, the deleted row disappears, and returning to the list shows the same content row |
| `pullDown_refreshesAndShowsTheContentIndicator` | An explicit pull shows the `sessions_reloading` content row while the list fetch is gated, loads the new row, clears the row, and a second fast pull finishes without leaving it visible |
| `deleteDialog_fitsLargerAccessibilityFontScale` | Delete dialog at a 1.5x system font scale: title and body wrap inside the surface padding, both actions stay visible, and the previous scale is restored and verified |
| `emptyList_createsPhoneSession_andOpensChat` | Empty list posts a phone session with blank title, opens its chat without a placeholder title, then shows the content title after the first message |
| `listFailure_showsError_andRetryLoadsSessions` | First list call fails with 503, error and Retry appear, retry loads sessions |
| `reload_usesContentIndicator_andKeepsStatusPillDistinct` | A held list reload shows the in-content `Reloading sessions` row below the header and above `+ New Session`; exactly one progress indicator sits between them and intersects neither, alongside the amber `Bridge checking` pill |
| `bridgeOffline_showsOfflinePillWithoutReloadIndicator` | A stopped bridge shows the `Bridge offline` pill and Retry without any reload indicator |
| `statusIcons_stayVisibleWithSuccessTone_onListChatAndDecision` | Connected session list, chat and decision screens show both status icons without state labels and capture screenshots |
| `statusIcons_stayVisibleInPlace_duringCheckingAndOfflineOnChatAndDecision` | Gated history and card requests show `Bridge checking` on chat and decision, then connected and offline, with both icons visible and the same icon bounds in every state |
| `notificationIntent_opensChat_andNewIntentSwitchesToDecision` | Notification-style extras open chat directly; a later intent switches to a decision |
| `slowHistory_showsHeaderAndRowsBeforePreviews` | With history requests blocked the header and rows show `No messages yet`, then the preview fills in when history returns |

The delete dialog checks assert the shape and spacing tokens from the design system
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
- delete confirmation with Cancel and Delete;
- status bar, keyboard/IME and dark-theme rendering in those states.

Findings from that pass:

| ID | Severity | Status | Finding |
|---|---|---|---|
| P1 | High | Fixed on this branch | The app drew under the status bar (`Sessions` at y=56, `Bridge checking` pill at y=70, decision `Back` at y=84; upper taps hit the status bar). `enableEdgeToEdge` plus `WindowInsets.safeDrawing` on the list, chat and decision screens now reserve the status/nav bars. |
| P1 | High | Fixed on this branch | Opening a chat auto-focused the composer and the keyboard panned the window: header and history moved off-screen (semantics bounds `[0,0][0,0]`) and left a blank area. The activity now uses `adjustResize`, the chat applies `safeDrawing` including IME insets, and the emulator test asserts a sent message stays visible while the keyboard is open. |
| P2 | Medium | Fixed on this branch | In the dark theme the navigation bar stayed light grey with a dark gesture pill. `enableEdgeToEdge` uses transparent system bars with icon appearance derived from the system dark-mode setting; the screens draw their surface behind the bars. |
| P2 | Medium | Fixed on this branch | Session previews and chat messages showed raw Markdown: `[PR #65](https://github.com/...)`, backticks around `main` and code paths. The shared phone renderer now converts Markdown to plain text in previews and chat messages, keeping previews on one line for ellipsis. |
| P2 | Medium | Fixed on this branch, [#69](https://github.com/Chris-1995/agent-everywhere/issues/69) | Cold list loading on the phone showed only a full-screen spinner, with no header or status, for about 13 seconds. `sessionsWithMessages` fetched ten sessions and their last five messages before anything was shown. `SessionsFlow` now loads the session list first and fetches each history in parallel, so the list appears after one request and previews fill in as they arrive. |
| P2 | Medium | Fixed on this branch, [#70](https://github.com/Chris-1995/agent-everywhere/issues/70) | Every session row carried a red `Delete` button that consumed horizontal space and dominated the list, truncating titles and previews. The destructive action now sits in a row overflow menu behind a muted icon; the confirmation dialog is unchanged. |
| P3 | Low | Fixed on this branch, [#71](https://github.com/Chris-1995/agent-everywhere/issues/71) | The pull-to-refresh overlay indicator overlapped the top of the `+ New Session` row while reloading, and the unlabelled `Bridge checking` status pill was easy to confuse with the reload spinner. The overlay is disabled; reloads show one `Reloading sessions` row in the content flow between the header and the list, and the checking pill carries its own `Bridge checking` label. `reload_usesContentIndicator_andKeepsStatusPillDistinct` asserts the bounds and takes reload/offline screenshots. |

The fixed layout findings are verified by the emulator screenshots and the keyboard-open
chat test; plain-text Markdown rendering is covered by `markdown_rendersAsPlainText_inPreviewAndChat`;
the single loading indicator and distinct status pills are covered by
`reload_usesContentIndicator_andKeepsStatusPillDistinct` and
`bridgeOffline_showsOfflinePillWithoutReloadIndicator`. The physical Poco run was stopped
after MIUI blocked background activity starts; the CI emulator is the primary target.
