# Research: what happens to the bridge connection while the phone screen is locked

Ticket: #181. Branch: `research-phone-background`. Map: #180. Checked on 2026-12-22
against the code on `main` at `5081de9` and the Android background docs linked below.

## How the app talks to the bridge

`BridgeClient` is plain HTTP request/response, no WebSocket, no push, no subscription:
`shared/src/commonMain/kotlin/de/hohlbein/agenteverywhere/shared/BridgeClient.kt:12-76`,
implemented with `HttpURLConnection` in
`shared/src/jvmCommonMain/kotlin/de/hohlbein/agenteverywhere/shared/HttpBridgeClient.kt:4,13-15`
(connect timeout 5 s, read timeout 30 s, `HttpBridgeClient.kt:357,372-373`).

Three loops sit in the app, all of them request-driven:

| Loop | Where | Trigger |
|---|---|---|
| Turn poll while an answer runs | `HttpBridgeClient.kt:158-196` (`while(true)`, `TURN_POLL_MS`/`RETRIES` at `:10-11`), started from `ChatState.send` on `Dispatchers.IO` (`shared/.../ChatState.kt:165-175`) | only after the app itself sent a message |
| Session list re-fetch | `shared/src/commonMain/.../SessionsFlow.kt:71-161`, loop from `:82` — re-fetches, but has **no** time-based timer, no interval | initial load, pull-to-refresh, retry, VPN edge, deep link |
| Pending-elsewhere poll | `shared/src/jvmCommonMain/.../ui/AeChatScreen.kt:151-158` (`delay(1000)`, `ACTIVITY_POLL_MS` in `shared/src/commonMain/.../Activity.kt:92`) | only while a chat screen with a foreign pending turn is composed |

Owner of all three: the Compose scope of the activity. `PhoneApp` uses
`rememberCoroutineScope()` and passes it to `SessionsFlow`
(`app/src/main/kotlin/de/hohlbein/agenteverywhere/PhoneApp.kt:40,51-61`); the chat loop
hangs on the `rememberCoroutineScope()` of `AeChatScreen` (`AeChatScreen.kt:104,208,229`);
the VPN callback writes through a third one (`PhoneApp` → `PhoneStatus.kt:19-24`). The
instance is created once in `setContent` (`MainActivity.kt:63-65`). `GlobalScope` and
`ProcessLifecycleOwner` do not occur in the repository.

## What happens when the screen locks

Nothing stops and nothing restarts.

- No lifecycle handler in the phone module: `ON_STOP`/`ON_PAUSE`/`LifecycleEventObserver`
  appear only in the three car screens (`car/.../SessionsScreen.kt:69`,
  `car/.../ChatScreen.kt:45`, `car/.../DecisionScreen.kt:47`), never under `app/`.
- No service, worker, alarm or receiver: `WorkManager`, `CoroutineWorker`, `AlarmManager`,
  `BroadcastReceiver`, `JobScheduler`, `FirebaseMessaging`, `startForeground` — zero hits
  in the repository.
- `app/src/main/AndroidManifest.xml` holds only the four `<uses-permission>` entries
  (`:3-6`) and one `<activity>` (`:19-27`). `app/src/debug/AndroidManifest.xml:1-5` adds
  only cleartext.
- The one service the phone does use is inherited: `app` includes the `car` module
  (`app/build.gradle.kts:61`), whose manifest merges in
  `<service ...NotificationReplyService>` (`car/src/main/AndroidManifest.xml:20-22`,
  plus `CarAppService` at `:11-18`). The URL is wired in `MainActivity.kt:61,80`.
- Locking the screen therefore neither cancels nor revives anything by design; what
  Android does next is its own decision. `LaunchedEffect(Unit) { flow.load() }`
  (`PhoneApp.kt:71-73`) runs exactly once per composition, so a killed process starts
  from nothing until the owner opens the app again.

## Where the notification comes from

Everything is built in `car/src/main/kotlin/de/hohlbein/agenteverywhere/car/CarNotifications.kt`:
`buildAnswerNotification` with `NotificationCompat.MessagingStyle` (`:118-141`), reply
action with `RemoteInput` and `PendingIntent.getService` (`:31-55`), mark-as-read
(`:57-73`), `postAnswerNotification` = `notify()` (`:143-156`), failure variant
(`:158-201`), channel `ensureMessageChannel` (`:75-84`) created in `MainActivity.onCreate`
(`MainActivity.kt:58`).

On the phone exactly one caller exists: `PhoneChatScreen` passes
`onAssistantAnswer = { postAnswerNotification(...) }` (`app/.../PhoneChatScreen.kt:108-116`),
and that callback fires only after a successful send of the owner's own message
(`AeChatScreen.kt:208-216` send button, `:229-235` inline control). The 1 s pending loop
(`AeChatScreen.kt:151-158`) does **not** call it.

The only path that survives the app being closed is the reply from the notification
shade, which runs in its own service scope
(`car/.../NotificationReplyService.kt:28,45-85`, `START_NOT_STICKY` at `:42`, self-stop
at `:82`) and posts the answer itself (`:61-69`).

## What the car module already has

- Own scope per screen: `CoroutineScope(SupervisorJob() + Dispatchers.IO)`
  (`car/.../SessionsScreen.kt:47`), `ON_START -> reload()`, `ON_DESTROY -> vpn.stop();
  scope.cancel()` (`:68-83`); same shape in `car/.../ChatScreen.kt:44-59` and
  `car/.../DecisionScreen.kt:33-…`.
- VPN callback with auto-reload (`car/.../SessionsScreen.kt:61-66`,
  `car/.../ChatScreen.kt:37-42`).
- 1 s poll of a foreign turn (`followPendingTurn`, `car/.../ChatScreen.kt:69-78`).
- A real started service: `NotificationReplyService`.
- No `WorkManager` anywhere. The `sleep`/`poll` calls under `.github/` are CI waiting,
  not app runtime (`.github/scripts/android_auto_e2e.py:77,409,418`,
  `.github/workflows/android-auto.yml:135`).

## Reconnect and VPN state

`rememberReconnect(key, vpnConnected, loaded, unreachable, onReconnect)`
(`shared/src/jvmCommonMain/.../ui/AeUi.kt:86-101`) fires once per key change and only
when `shouldReloadOnVpnReconnect` holds (`shared/.../ConnectionStatus.kt:85-86`: VPN back
**and** (`!loaded || unreachable`)). One HTTP load, no backoff, no timer, no second
attempt by itself. Call sites: `PhoneApp.kt:65-69`, `AeChatScreen.kt:160-168`,
`AeDecisionPage.kt:73-78`.

`isVpnConnected` reads the `TRANSPORT_VPN` flag of the active network
(`shared/src/androidMain/.../VpnWatcher.kt:8-15`); `VpnWatcher` registers
`registerDefaultNetworkCallback` and reports `onAvailable`/`onLost`/`onCapabilitiesChanged`
(`VpnWatcher.kt:17-45`), started from `rememberVpnConnection`
(`app/.../PhoneStatus.kt:16-29`). Without the tunnel both indicators read OFFLINE
(`ConnectionStatus.kt:26-32`, labels `:22-24`, tone `:42-51`), rendered in
`AeSessionsScreen.kt:93-97,123` (which also sets `actionsEnabled = !status.offline`) and
in the chat `AeChatScreen.kt:195-202,284`.

## Where the message is lost

1. The answer notification is produced only inside the send coroutine of the chat
   composition (`AeChatScreen.kt:208-216` → `PhoneChatScreen.kt:108-116`). When Android
   kills the app after the screen goes off, that coroutine and its composition are gone,
   and nothing in `app/src/main/AndroidManifest.xml:19-27` replaces them — no service, no
   worker, no alarm.
2. Nothing else asks the bridge either: the session list loads once per composition
   (`PhoneApp.kt:71-73`), on pull-to-refresh (`:114`), on the retry row (`:122`), on a
   VPN edge (`:65-69`) and on a deep link (`:75-77`). An answer that finishes while the
   screen is locked — in another channel or on another device — produces neither a
   pending poll (that one needs a composed chat, `AeChatScreen.kt:151-158`) nor a
   notification. It waits in the bridge until the owner opens the app.

## Options the decision in #182 has to weigh

| Option | What it buys | What it costs |
|---|---|---|
| Foreground service holding the HTTP connection / turn watch | answers arrive within about a second while the phone sleeps | a standing notification, battery, and a service that must survive `onTaskRemoved` and Android's own restrictions ([foreground services](https://developer.android.com/develop/background-services)) |
| WorkManager periodic worker polling the bridge | no standing notification, survives process death and Doze windows | delay of minutes and Doze batching; the app still cannot react instantly ([WorkManager](https://developer.android.com/topic/libraries/workmanager)) |
| FCM data message pushed by the bridge when a turn finishes | instant, cheapest on battery while idle | Firebase project, Play Services on the device, a server credential on the Pi, and the bridge needs to know which device to wake ([Firebase Cloud Messaging](https://firebase.google.com/docs/cloud-messaging)) |
| Reconnect on screen-on / app open | nothing to run while asleep | the owner has to open the app to learn that the answer came, which is what he asked to stop |

Whatever is chosen, Doze and app standby still apply while the screen is off
([Doze](https://developer.android.com/training/scheduling/doze), [background execution
limits](https://developer.android.com/about/versions/oreo/background)), and a battery
optimisation exemption is the usual way out of that — that part is an owner decision, not
a technical one.

## Sources

- Code paths above, `main` at `5081de9`, read 2026-12-22.
- [Foreground services](https://developer.android.com/develop/background-services),
  [WorkManager](https://developer.android.com/topic/libraries/workmanager),
  [Firebase Cloud Messaging](https://firebase.google.com/docs/cloud-messaging),
  [Doze](https://developer.android.com/training/scheduling/doze),
  [Background execution limits](https://developer.android.com/about/versions/oreo/background),
  all read 2026-12-22.
