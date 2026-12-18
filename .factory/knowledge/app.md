# App: modules, car templates, voice, build

Modules (#4):

- `shared`: Kotlin Multiplatform (`commonMain`): models, bridge HTTP client, session and
  card state, shared actions.
- `app`: Compose Multiplatform: phone UI now, desktop later.
- `car`: Android library: `CarAppService`, screens, template builders. Depends on `shared`,
  never on Compose. The phone APK packages `app` and `car`.

Application ID: `de.hohlbein.agenteverywhere`.

## Car (Android Auto)

- Manifest: service with action `androidx.car.app.CarAppService` and category
  `androidx.car.app.category.MESSAGING`; `minCarApiLevel` metadata 7 (`ConversationItem`
  needs Car API 7). `automotive_app_desc.xml` declares both `notification` and `template`.
- `MessageTemplate` is one message with up to two actions, not a chat container.
  Conversations are `ConversationItem`s inside a `ListTemplate` (or `SectionedItemTemplate`).
- Session list: `ListTemplate` with one `ConversationItem` per opencode session from
  `GET /sessions`. Chat: `ListTemplate` with one `ConversationItem`, latest five messages
  (the template truncates at ten). Everything comes from the bridge.
- Waiting for the answer: template `setLoading(true)` while pending, `invalidate()` when the
  answer or an error arrives. `onGetTemplate` uses cached state only; the network runs in a
  coroutine. No interim text messages.
- Voice: the host's reply affordance on `ConversationItem` delivers the recognised text to
  `ConversationCallback.onTextReply(replyText)`. `MessagingStyle` notifications with a reply
  `Action` and `RemoteInput` are required by the category and feed the same shared send.
  Text goes unchanged to the bridge, no second confirmation.
- Decisions: `ListTemplate` rows built from `GET /sessions/<id>/card`, option tap calls
  `POST /sessions/<id>/decision`, "Send and end" sends `end: true`.

## Phone (Compose Multiplatform)

- First slice: the decision page rendered from the card, with "Send" and "Send and end".
  Option hints and the recommended option are shown; the button shows a spinner and is
  disabled while a request is in flight; a closed card (404) shows a short message. No phone
  chat in the first slice.

## Build and test

- The Pi cannot build Android; GitHub Actions does (#6). The workflow builds a debug APK.
  Signing uses a fixed keystore stored in GitHub Actions secrets, so updates install over
  the old app.
- Delivery: the Pi downloads the artifact with `gh run download`; with the phone on Pi USB,
  `adb install -r` installs it. The APK is also offered as an HTTPS download in the tailnet.
- Desktop Head Unit runs on the developer's computer, not the Pi (aarch64, no Android
  Studio): SDK package `extras;google;auto`, Android Auto app on the phone (updated, signed
  in), Android Auto developer mode (tap Version 10 times), Start head unit server, USB
  debugging, `adb forward tcp:5277 tcp:5277`, then
  `$ANDROID_SDK/extras/google/auto/desktop-head-unit`. On Linux add `libc++1`, `libc++abi1`
  and glibc 2.32 or later.
