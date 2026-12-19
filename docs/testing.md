# Phone testing

The phone UI is tested on a real phone and on an Android emulator with the same
instrumented suite. Both use the real `MainActivity`, the real `HttpBridgeClient` and a
local HTTP fake bridge, so no live opencode session or tailnet bridge is touched.

## Instrumented E2E suite

- Source: `app/src/androidTest/kotlin/de/hohlbein/agenteverywhere/`.
- `FakeBridgeServer` listens on `127.0.0.1` and implements the bridge calls used by the
  phone: sessions, history, create, say, card, decision and delete. It records every
  request so assertions can check method, path and JSON body.
- Debug builds accept the intent extra `bridge_url` (`MainActivity.EXTRA_BRIDGE_URL`);
  release builds ignore it. `app/src/debug/AndroidManifest.xml` allows cleartext traffic
  for the local debug bridge only.
- Test tags in the Compose screens keep the tests independent of text position and
  language: `new_session`, `session_row_<id>`, `session_delete_<id>`,
  `delete_cancel`, `delete_confirm`, `chat_back`, `chat_input`, `chat_send`,
  `decision_back`, `decision_option_<question>_<option>`, `decision_send`,
  `decision_send_end`.
- Every test saves screenshots at its main states through `UiAutomation.takeScreenshot()`
  into the app's external `screenshots` directory. In CI the workflow downloads them with
  the test XML, Gradle reports and `logcat.txt` as artifact `phone-e2e-results` from both
  success and failed runs.

Cases in `PhoneE2ETest`:

| Test | Flow |
|---|---|
| `sessionList_opensChat_andSendsReply` | Session list with kind icon and preview, open chat, send a reply, assert the bridge receives the exact text and shows the answer |
| `chat_showsWaiting_andSendFailureKeepsText` | Pending answer shows waiting state; an HTTP 503 restores the failed draft and shows the error |
| `decision_selectsAnswers_andEndsCard` | Select and send an option, select a second one, send and end, assert posted question/option/end flags and closed UI |
| `delete_asksFirst_andRemovesOnlyConfirmedSession` | Cancel keeps the row and sends no DELETE; confirm removes only that session and sends DELETE |
| `emptyList_createsPhoneSession_andOpensChat` | Empty list posts a phone session with blank title and opens its chat |
| `listFailure_showsError_andRetryLoadsSessions` | First list call fails with 503, error and Retry appear, retry loads sessions |
| `notificationIntent_opensChat_andNewIntentSwitchesToDecision` | Notification-style extras open chat directly; a later intent switches to a decision |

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
  reports and logcat as `phone-e2e-results`. The job is required on the `main` branch
  protection so a phone E2E failure blocks merging.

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

Findings from that pass, still open:

| ID | Severity | Finding |
|---|---|---|
| P1 | High | The app draws under the status bar. `Sessions` title bounds start at y=56 (status bar to about y=96), the `Bridge checking` pill sits at y=70 and overlaps the clock/icons, and the decision `Back` label starts at y=84. Taps on the upper part of that Back label (y=115/130) did not trigger it; only near its lower edge (y=138) did. Top-level screens need status-bar insets and a non-overlapping top bar. |
| P1 | High | Opening a chat auto-focuses the composer and opens the keyboard. The window is panned up instead of resized: the chat header and all history move off-screen (semantics bounds `[0,0][0,0]`) and the upper half of the screen is blank above the input. Pressing Back to hide the keyboard brings header and history back. Fix the activity/window IME mode and reserved insets, or do not auto-open the keyboard. |
| P2 | Medium | In the dark theme the Android navigation bar stays light grey with a dark gesture pill, creating a bright strip under the dark app. Set the system bar appearance/background in both themes. |
| P2 | Medium | Session previews and chat messages show raw Markdown: `[PR #65](https://github.com/...)`, backticks around `main` and code paths. Either render Markdown or produce a plain-text preview/body for the phone. |
| P2 | Medium | Cold list loading on the phone shows only a full-screen spinner, with no header or status. In the manual pass it took about 13 seconds. `sessionsWithMessages` fetches ten sessions and their last five messages before anything is shown; consider showing the shell/list first or parallelising and caching. |
| P2 | Medium | Every session row carries a red `Delete` button. It consumes horizontal space and dominates the list, truncating titles and previews; a row overflow/menu or swipe action should carry the destructive action. |
| P3 | Low | The pull-to-refresh indicator overlaps the top of the `+ New Session` row while reloading, and the `Bridge checking` status pill is easy to confuse with the reload spinner. Keep one clear loading indicator in the content area. |

These findings are intentionally not encoded as expected behavior in the E2E tests.
Screenshots from each run are the visual record; after the layout fixes the same flows
should add assertions for status bar/no overlap, the keyboard-open state, navigation bar
theme and plain-text previews.
