# Research: Android Auto voice cut-off and text input paths (#157)

Stand 2026-12-21. Sources: AndroidX Car App Library 1.7.0 sources, developer.android.com
messaging and template guides, and the code in `car/`, `shared/`, `app/` and the E2E
scripts.

## Short answer

The cut-off is not in this app. A `ConversationItem` supplies only one callback for
replies, `ConversationCallback.onTextReply(String replyText)`; there is no listening
start/stop, partial text, timeout, silence or cancel callback, and no parameter to
configure recognition length or end-of-utterance detection
(`androidx/car/app/messaging/model/ConversationCallback.java`,
`ConversationCallbackDelegate.java`). Android Auto runs the speech recognition;
Google's messaging guide says Android Auto "puts a transcription of the user's response
into the reply Action". The exact silence timeout and maximum utterance length of the
pinned host are not published in the library or developer docs and are **unverified**.

## How the reply on ConversationItem works

- `ConversationItem` automatically displays actions for playing a message, marking it
  read and replying, handled through the `ConversationCallbackDelegate` supplied when
  building the item (templated messaging guide).
- `ConversationCallback` has exactly two methods: `onMarkAsRead()` and
  `onTextReply(String)`. The host owns the reply UI and the recognition session; the app
  receives one final string.
- Consequences: the app cannot raise or remove the silence threshold, extend the maximum
  duration, disable end-of-utterance detection, request partial results or learn that the
  host stopped listening. A pause is treated as finished by the host's end-of-speech
  detection. If a long utterance is capped, the app receives a shorter string with no
  flag distinguishing it from a complete reply. The app also has no TTS control; long
  answers being cut while read out is host playback of the `CarMessage` bodies.
- What the app can control is what happens around the callback: which template is shown,
  whether an extra action opens a different input screen, or whether the app records
  audio itself.

## Input APIs in 1.7.0

- `SearchTemplate` with `SearchCallback` (`onSearchTextChanged`, `onSearchSubmitted`):
  the only general text-entry template with a head-unit keyboard. The design guide says
  the keyboard is available while parked; while driving the keyboard is unavailable and
  speech-to-text is used. `setShowKeyboardByDefault` defaults to `true`, the host decides
  keyboard visibility by driving state. The semantics are search: the template is a
  search bar with results the app updates as text changes. Using it as a chat composer
  needs result content. Whether its speech input shares the reply cut-off is unverified.
- `InputCallback` (`@RequiresCarApi(2)`, `onInputSubmitted`/`onInputTextChanged`): its only
  consumer in 1.7.0 is `InputSignInMethod`; `SignInTemplate`'s body is parked-only. A
  parked-only sign-in screen, not a chat input.
- `ParkedOnlyOnClickListener`: wraps a listener that runs only while parked; otherwise
  the host shows that the action is parked-only. Recommended for actions that direct the
  user to the phone; `CarContext.requestPermissions` should also be invoked from one.
- `CarAudioRecord` (`@RequiresCarApi(5)`): the app records the car microphone itself.
  `CarAudioRecord.create(carContext)` needs `RECORD_AUDIO`, delivers 16 kHz `audio/l16`
  in 512-byte reads, the app calls `stopRecording()` when its own processing finds end of
  speech, and the host can close the microphone (next `read` returns `-1`). It needs the
  `app-projected` artifact, which the app does not depend on (`car/build.gradle.kts` has
  only `androidx.car.app:app:1.7.0`); there is no recording or recognition code, and the
  README says speech processing is not built (Vosk/Piper on the Pi are planned). A
  recorder button could record past pauses and send longer audio for recognition on the
  Pi, but that is a new feature, not an existing path. `RECORD_AUDIO` is already
  declared in `app/src/main/AndroidManifest.xml`.
- Notification `RemoteInput` reply: on the head unit Android Auto dictates the
  transcription; on the phone notification shade the system keyboard can type. A 2022
  report said Android Auto offered no typing for notification replies even when parked;
  unverified for 18.2.
- Phone app: `AeChatScreen` has an `OutlinedTextField` (IME Send); `PhoneChatScreen` adds
  an on-device `SpeechRecognizer` microphone button. This is the existing free-text path
  and needs the phone in hand, so a parked-only "open on phone" action could link to it.
- `Row` has no input field and 1.7.0 has no `TextField` class.

## Capturing long text in parts

Current code cannot join parts. `ChatTemplate.chatCallback` maps `onTextReply` straight to
`onReply`; `ChatScreen.reply` calls `state.send(text)`; `ChatState.send` returns `false`
while `waiting` or when messages are missing or the text is blank. The bridge
`/sessions/<id>/say` returns 409 while a turn is pending (`bridge.py`). There is no draft,
concatenation or multi-part endpoint. So today one spoken reply becomes one opencode turn
and one answer, a reply during a pending answer is silently dropped, and a later reply
starts a new turn. Joining short utterances needs a staged composer in app or bridge: show
the collected chunks and send on an explicit Send; a "continue" voice reply cannot resume
a truncated host utterance. Without a truncation flag, a user "send / add more" control is
the reliable trigger.

## Current chat rendering

`buildChatTemplate` produces a `ListTemplate`: status rows, one `ConversationItem` when
loaded, optional error row. `recentMessages` filters blank messages and takes the last
`CHAT_TURNS = 10`; `carMessage` sets sender, full text, timestamp, read. While loading,
`loadingTemplate` is returned and the chat screen sets no action strip. The session list
also uses a `ConversationItem` per session with a no-op `ConversationCallback`, so a reply
from that screen does nothing.

## Pinned Android Auto 18.2 and DHU E2E

`android-auto.yml` pins Android Auto 18.2.6646 `x86_64` (APKMirror) on an API 35
`google_apis_playstore` emulator started with `-noaudio`, runs the DHU `--headless` with
`SDL_AUDIODRIVER=dummy` at the default 720p config, and sends only `focus video`, `tap`
and `screenshot`. It opens Agent Everywhere, waits for `GET /sessions?limit=10&history=5`
from the fake bridge and stops; it never opens a chat, triggers a notification reply,
types on a keyboard or feeds audio. The fake bridge has no `/say`. So the job can show
listing and session loading but cannot measure the voice cut-off (no microphone, no
Google account). An on-hardware measurement is needed: real phone with AA 18.2 and a head
unit or DHU with audio, temporary logging in `onTextReply` of timestamp and text length,
dictation with controlled pauses and long monologues, parked and driving, plus the same
through `SearchTemplate` speech input and notification reply. Only then are the host's
actual silence timeout, maximum duration and parking differences established.
