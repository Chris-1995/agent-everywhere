# Research: Android Auto messaging notifications (#159)

Stand 2026-12-21. Sources: AndroidX Car App Library 1.7.0 sources, developer.android.com
messaging/notification guides, and the code in `car/`, `app/` and
`.github/scripts/android_auto_e2e.py`.

## What Android Auto requires

- The app declares
  `<meta-data android:name="com.google.android.gms.car.application" android:resource="@xml/automotive_app_desc"/>`
  and `automotive_app_desc.xml` contains `<uses name="notification" />` (and
  `<uses name="template" />` for the templated UI). Current code passes
  (`car/src/main/res/xml/automotive_app_desc.xml`, `car/src/main/AndroidManifest.xml`).
- Notification shape: `NotificationCompat.MessagingStyle` with a reply `Action`
  (`SEMANTIC_ACTION_REPLY`, `setShowsUserInterface(false)`, exactly one `RemoteInput`,
  `PendingIntent` with `FLAG_MUTABLE | FLAG_UPDATE_CURRENT`) and a mark-as-read `Action`
  (`SEMANTIC_ACTION_MARK_AS_READ`, `setShowsUserInterface(false)`), handled by a `Service`.
  User `Person` needs a non-empty name; senders need unique keys. Current code passes
  (`CarNotifications.kt`, `CarMessaging.kt`, `NotificationReplyService.kt`).
- Channel importance controls the car behaviour: `IMPORTANCE_HIGH` gives a heads-up
  notification (HUN), `IMPORTANCE_DEFAULT` or above gives the notification-center badge,
  every importance shows in the notification center (`CarAppExtender` javadoc). Current
  code creates channel `"messages"` at `IMPORTANCE_HIGH` in `ensureMessageChannel`
  (`CarNotifications.kt`), called from `MainActivity.onCreate` and both builders.
- Android 13+ needs the runtime `POST_NOTIFICATIONS` permission. `app` declares it and
  `MainActivity.onCreate` requests it via `ActivityResultContracts.RequestPermission()`;
  the callback ignores the result, so a denial has no retry path.
- `CarAppExtender` / `CarNotificationManager` are not required for Android Auto:
  Google's Android Auto messaging guide posts with `NotificationCompat.Builder` +
  `NotificationManagerCompat.notify`, as the current code does. They would matter on
  Android Automotive OS, which this app does not target.
- Android Auto reads phone notifications through its own notification listener
  (`com.google.android.projection.gearhead/...SharedNotificationListenerManager$ListenerService`);
  notification access on the phone must be granted (the E2E does that). Without it no
  app notification reaches the car.

## What the host shows

From the Android Auto notification design docs and support pages:

- Message notifications arrive as HUNs and persist in the notification center; the user
  can mute a conversation so later messages go only to the center. A HUN times out after
  a short interval.
- The card shows app icon, text, up to 3 action buttons (chosen by the host; developers
  cannot customize the set), optional avatar imagery. History covers the active Android
  Auto session; older history needs the templated UI.
- Tapping the notification on the car triggers mark-as-read; replying by voice fills the
  reply action's `RemoteInput`.
- `setOnlyAlertOnce(true)` makes a high-priority update alert only once in the HUN;
  updating the same notification then does not trigger another HUN.

## Concrete gaps in the current code

1. **No background trigger (most likely cause of "no notifications").** The only callers
   of `postAnswerNotification` are `PhoneChatScreen.kt` (after an in-app send),
   `ChatScreen.kt` (after an in-car reply) and `NotificationReplyService.kt` (after a
   notification reply). There is no poller, push receiver or service that posts when an
   agent answer arrives without a local send. An agent finishing work asynchronously
   never notifies.
2. **Notifications are posted while the chat screen is already visible** (phone and car),
   always at `IMPORTANCE_HIGH`. Templated messaging guidance says to lower importance to
   `IMPORTANCE_DEFAULT` or lower while the conversation screen is visible; the code does
   not observe screen visibility.
3. **Tap on the car notification likely dismisses instead of opening the app.**
   `markReadAction` runs `NotificationReplyService` with `ACTION_MARK_READ`, which only
   cancels the notification and stops the service. Nothing is marked read in app state or
   on the bridge; `contentIntent` (built to launch `MainActivity` with the session extras)
   may not be exercised by the car host. Unverified for Android Auto 18.2.
4. **Conversation shortcut missing.** No `ShortcutManagerCompat` / `ShortcutInfoCompat` /
   `setShortcutId` anywhere; `targetSdk` is 36. On phone Android 11+ a `MessagingStyle`
   notification without a shortcut is not a conversation notification. Whether Android
   Auto 18.2 needs `shortcutId` for per-conversation grouping or mute is unverified.
5. **Update semantics.** Only the newest answer is in the notification; a new answer for
   one session overwrites the previous `MessagingStyle` under the same notification id
   (`sessionId.hashCode()`), and without `setOnlyAlertOnce`/`setSilent`/grouping every
   update is likely a fresh HUN. Fixed sender keys `me`/`agent`, no icons or URIs.
6. **Debug/E2E reply path.** `NotificationReplyService.bridgeUrl` is a static set only by
   `MainActivity`; after a process restart for a reply it falls back to the default URL,
   losing the debug bridge URL. The E2E fake bridge implements only `POST /sessions` and
   `/channel`; a notification reply against it returns 404.
7. **Permission handling is silent and one-shot.** Both builders check
   `areNotificationsEnabled()` and return silently without a log or hint; a car-only user
   never opens `MainActivity`, so `POST_NOTIFICATIONS` is never granted.

## E2E and head-unit suppression

- `.github/scripts/android_auto_e2e.py` installs Android Auto and the debug APK, grants
  the Android Auto notification listener, opens the app in the DHU and asserts only
  `GET /sessions?limit=10&history=5`. It never launches `MainActivity`, never grants
  `POST_NOTIFICATIONS`, never posts or replies to a notification and never asserts
  delivery; diagnostics save no `dumpsys notification` and no notification screenshot. On
  the API 35 emulator a fresh install has `POST_NOTIFICATIONS` denied, so
  `areNotificationsEnabled()` would drop a notification even if one were posted.
- No documented blanket suppression of notifications from the foreground car app exists
  in the Android Auto docs; templated-messaging guidance suggests lowering importance
  while the conversation screen is visible, which implies the host would otherwise show
  it. Whether Android Auto 18.2 forwards the app's notification while the same app's car
  `ChatScreen` is foreground is unverified; it has never been exercised.
- Suppression could also come from Android Auto's own notification settings, phone DND or
  the denied app notification permission; the E2E checks none of these.

## How to verify

1. Check the permission:
   `adb shell dumpsys package de.hohlbein.agenteverywhere | grep -i -A2 POST_NOTIFICATIONS`;
   grant with `adb shell pm grant de.hohlbein.agenteverywhere android.permission.POST_NOTIFICATIONS`
   in the emulator, or launch `MainActivity` and accept the prompt.
2. Confirm the Android Auto listener grant (already in the E2E script).
3. Trigger a post: open `MainActivity` with the debug bridge URL and send from the phone
   app, or add `POST /sessions/<id>/say` to the fake bridge and reply from the car.
4. Check the phone:
   `adb shell dumpsys notification --noredact | grep -A40 -i agenteverywhere`, plus
   `adb logcat -d | grep -i notification`.
5. Check the host: DHU screenshot right after the post for the HUN (`Dhu.screenshot`), then
   the notification center. Add `dumpsys notification --noredact` and those screenshots
   to the `car-e2e` artifacts; assert the `NotificationRecord` (MessagingStyle extras and
   reply action) on the phone before judging DHU output.
6. Verify the consumer-facing path the app lacks today: trigger an agent answer with the
   phone and car app in the background and confirm a notification is posted at all.
