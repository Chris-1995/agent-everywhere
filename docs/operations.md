# Operations

## Bridge

In the repo the systemd unit lives at `deploy/agent-everywhere.service` and is installed as
`/etc/systemd/system/agent-everywhere.service`. It runs `bridge.py` on `127.0.0.1:8787`,
starts on boot and restarts on failure.

```bash
sudo install -m 644 deploy/agent-everywhere.service /etc/systemd/system/agent-everywhere.service
sudo systemctl daemon-reload
sudo systemctl enable --now agent-everywhere.service
systemctl status agent-everywhere.service
journalctl -u agent-everywhere.service -f
```

For a one-off run without the service:

```bash
python3 bridge.py --port 8787
```

State lives under `~/.local/share/agent-everywhere/`, overridable with
`AGENT_EVERYWHERE_STATE`. There is one JSON file per session with the channel card under
`meta/` and one with the decision card under `cards/`.

New sessions are created in the OpenCode project of `AGENT_EVERYWHERE_SESSION_DIRECTORY`
(default `/home/pi/code`, absolute path); the service unit sets it explicitly so creation
does not depend on the bridge's working directory. The bridge sends it as
`location.directory` on `POST /api/session`. `GET /sessions` still lists sessions from all
OpenCode projects so existing sessions stay reachable from the app.

Calls:

```bash
curl localhost:8787/health
curl "localhost:8787/sessions?limit=10"
curl -X POST localhost:8787/sessions -d '{"title":"question on the treadmill","channel":"notebook"}'
curl -X POST localhost:8787/sessions/<id>/say -d '{"text":"What was in the nightly run yesterday?"}'
curl localhost:8787/sessions/<id>/channel
curl "localhost:8787/sessions/<id>/history?limit=50"
curl -X POST localhost:8787/sessions/<id>/channel -d '{"channel":"car"}'
curl -X POST localhost:8787/sessions/<id>/card -d @card.json
curl localhost:8787/sessions/<id>/card
curl -H 'Accept-Encoding: gzip' localhost:8787/sessions/<id>/card
curl -X POST localhost:8787/sessions/<id>/decision -d '{"question":"q1","option":"a","end":false}'
curl -X DELETE localhost:8787/sessions/<id>
```

`POST /sessions/<id>/say` prepends the context card and posts the prompt. The wait
(`/api/experimental/session/<id>/wait`, subprocess timeout 120 s) and history read
(`order=asc&limit=50`) run in a background thread, stored under `turns/` in the state
directory. When the turn finishes within about a second the response is the assistant
text parts joined in order, without reasoning parts, and the assistant message's `time`
(0 when none exists):

```json
{"accepted": true, "answer": "…", "time": 1796755116879,
 "user": {"id": "msg_…", "text": "…", "time": 1796755116000}}
```

A longer turn returns 202 immediately with its state for the client to poll:

```json
{"accepted": true, "pending": true, "turn": "<id>", "partial": "first words …",
 "user": {"id": "msg_…", "text": "…", "time": 1796755116000}}
```

`partial` is the growing text of the current assistant answer (only `type: "text"` parts;
reasoning and tool parts are dropped), refreshed in the background while the turn runs.

`GET /sessions/<id>/turn?turn=<id>` (also `GET /sessions/<id>/turn/<id>`) returns 202
with the latest `partial` while the turn is running, then the same 200 answer object when
it completes. A timed-out wait call is retried in the background rather than turning the
HTTP request into a 504.
A pending turn saved before a bridge restart is picked up again by the next poll. A failed
turn returns 502 with an `error` text. A turn replaced by a newer prompt stays readable
for an hour (`TURN_ARCHIVE_TTL`), so a client still polling an older turn id gets its
answer instead of a 404 when another message starts meanwhile. An unknown turn returns
404.
`GET /sessions` adds `kind` (`general`, `decision`, `work`, `factory`) to each session
using the rule in `design.md` (decision card first, then software-factory workspace,
then the agent name, else `general`).

`GET /sessions/<id>/card` returns gzip when the request carries `Accept-Encoding: gzip`,
plain JSON otherwise. A missing or closed card returns 404, a body without a `questions`
list returns 400.

`POST /sessions/<id>/decision` answers a stored card. The body carries `question`,
`option` and `end`. A missing or closed card returns 404, an unknown question or option
returns 400. The first answer per question wins and is stored under `answers` in the card
file: it posts a prompt with the channel's context card in front and a sentence
`Decision: <question label>: <option label>`. The same answer again returns 200 without
a prompt, a different option returns 409. With `end: true` the card is closed after the
answer; later `GET .../card` and decisions return 404.

### Voice messages (audio)

`POST /sessions/<id>/audio` takes a recorded voice message, transcribes it with OpenCode
Go and starts a normal turn with the transcript. The context card, the turn polling and
the answer work exactly like `/say`, and the transcript is returned as `user.text`.
Unlike `/say` it takes a raw body, not JSON:

- `audio/l16` (also `audio/pcm`, `application/octet-stream`): raw 16 kHz mono signed
  16-bit little-endian PCM.
- `audio/wav`: a WAV file with the same format (16 kHz, mono, 16-bit).
- `multipart/form-data` with one audio part: content type `audio/wav`, `audio/x-wav`,
  `audio/wave`, `audio/l16`, `audio/pcm` or `application/octet-stream`, or a file name
  ending in `.wav`, `.pcm`, `.raw` or `.l16`. Other audio types (for example
  `audio/mpeg`) are rejected with 400: the bridge cannot decode them and would send
  noise to the model.

```bash
curl -X POST localhost:8787/sessions/<id>/audio \
  -H 'Content-Type: audio/l16' --data-binary @voice.pcm
curl -X POST localhost:8787/sessions/<id>/audio \
  -H 'Content-Type: audio/wav' --data-binary @voice.wav
curl -X POST localhost:8787/sessions/<id>/audio \
  -F 'file=@voice.wav;type=audio/wav'
```

The body cap is `AUDIO_MAX_BYTES` (16 MB, about 8 minutes of PCM). Longer recordings are
split into `AUDIO_CHUNK_SECONDS` (60 s) chunks with `wave`, one request each, and the
transcripts are joined. Audio lives only in the request memory; nothing is written to the
state directory or into history, only the transcript enters the session. The upload needs
a `Content-Length` header (a chunked body without one is answered with 400 "audio body
is empty"); an oversize body is drained and then answered with 413, so the car sees the
rejection instead of a broken pipe.

Transcription goes through OpenCode Go:
`POST https://opencode.ai/inference/go/openai/v1/chat/completions` with the audio-capable
chat model `opencode-go/mimo-v2.6-flash` (one constant `AUDIO_MODEL` in `bridge.py`; the
catalog also lists `mimo-v2.6-pro` and `gemini-4-argon` if German quality is weak). The
request carries the `input_audio` part (`format: wav`) and the German instruction
"Transkribiere die Sprachnachricht wortgetreu auf Deutsch. Gib nur den Text zurück.",
plus `x-opencode-session` with the session id, which Go requires.

The key comes from `OPENCODE_GO_API_KEY` or, when unset, from the opencode auth store in
`~/.local/share/opencode/opencode.db` (credential `opencode-go`). For the service, put it in
`/etc/agent-everywhere.env`; the unit reads that file optionally (`EnvironmentFile=-`):

```bash
printf 'OPENCODE_GO_API_KEY=%s\n' "$KEY" | sudo tee /etc/agent-everywhere.env
sudo chmod 600 /etc/agent-everywhere.env
sudo systemctl daemon-reload && sudo systemctl restart agent-everywhere
```

Errors: a missing key returns 503, an empty or invalid body 400 (also an unsupported
content type; send only the types above), an oversize body 413, a
busy session 409 (same turn lock as `/say`), a Go error 502 and a timeout 504; the body's
`error` carries the reason. The Go endpoint is not exercised in CI, only a fake one in
`tests/test_project.py`. A real check on 2026-12-23 got `HTTP 429 GoUsageLimitError`
(the monthly Go allowance was used up), so whether Go's chat-completions path forwards
the `input_audio` part for MiMo is still unverified; if it ever drops the part, switch
`AUDIO_MODEL`/`GO_INFERENCE_URL` to the model's native API from the Go catalog.

## Access from outside

The bridge listens on `127.0.0.1` only. For the phone it comes to the edge through Tailscale:

```bash
tailscale serve --bg --https 8445 http://127.0.0.1:8787
```

That makes it reachable inside the tailnet at `https://opencode-server.tail310833.ts.net:8445`
and not on the open internet. Funnel stays off. Port 8443 stays with the Bewerbungen
downloads.

Check from a device in the tailnet:

```bash
curl https://opencode-server.tail310833.ts.net:8445/health
```

## Android APK

The Pi cannot build Android. `.github/workflows/android.yml` builds the debug APK on GitHub
Actions and signs it with one fixed keystore, so every build installs over the previous one.
Pull requests, including forks and Dependabot, can run without repository secrets; the
workflow then skips the fixed keystore and builds with Android's debug key. A push to `main`
and a manual run require all four secrets and fail before Gradle when one is missing.

### Keystore and secrets (once)

The local original lives in `/mnt/oc-storage/keystore/` and is neither in git nor served:
`android.jks` plus its password in `password`. Generate it there:

```bash
mkdir -p /mnt/oc-storage/keystore
python3 -c 'import secrets; print(secrets.token_urlsafe(24))' \
  > /mnt/oc-storage/keystore/password
chmod 600 /mnt/oc-storage/keystore/password
PW=$(tr -d '\n' < /mnt/oc-storage/keystore/password)
keytool -genkeypair -v \
  -keystore /mnt/oc-storage/keystore/android.jks \
  -storetype PKCS12 \
  -alias agent-everywhere \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Agent Everywhere" \
  -storepass "$PW" -keypass "$PW" -noprompt
```

Store the keystore and its passwords in the repository's GitHub Actions secrets:

```bash
base64 -w0 /mnt/oc-storage/keystore/android.jks \
  | gh secret set ANDROID_KEYSTORE_BASE64 --repo Chris-1995/agent-everywhere
tr -d '\n' < /mnt/oc-storage/keystore/password \
  | gh secret set ANDROID_KEYSTORE_PASSWORD --repo Chris-1995/agent-everywhere
printf '%s' agent-everywhere \
  | gh secret set ANDROID_KEY_ALIAS --repo Chris-1995/agent-everywhere
tr -d '\n' < /mnt/oc-storage/keystore/password \
  | gh secret set ANDROID_KEY_PASSWORD --repo Chris-1995/agent-everywhere
gh secret list --repo Chris-1995/agent-everywhere
```

The Gradle build reads the secrets through `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`
and `KEY_PASSWORD`. `KEYSTORE_PATH` is empty when the signing step is skipped, and
`app/build.gradle.kts` then leaves the default debug signing in place.

### Get the APK onto the phone

The workflow uploads the artifact `agent-everywhere-debug` with `app-debug.apk`. Download it
on the Pi:

```bash
gh run download --repo Chris-1995/agent-everywhere \
  --name agent-everywhere-debug --dir ~/agent-everywhere-apk
```

Install `adb` once with `sudo apt-get install -y adb`. With the phone on Pi USB and USB
debugging enabled, check that it is listed and install over the old app:

```bash
adb devices
adb install -r ~/agent-everywhere-apk/app-debug.apk
```

`-r` keeps the app data. A `INSTALL_FAILED_UPDATE_INCOMPATIBLE` error means the installed
APK came from a different key; remove it once with
`adb uninstall de.hohlbein.agenteverywhere` and install again.

For download inside the tailnet, copy the APK to the served folder:

```bash
cp ~/agent-everywhere-apk/app-debug.apk \
  /mnt/oc-storage/agent-everywhere/agent-everywhere.apk
```

The Tailscale entry points at that folder:

```bash
sudo tailscale serve --bg --https=8446 /mnt/oc-storage/agent-everywhere
```

Then the APK is reachable at
`https://opencode-server.tail310833.ts.net:8446/agent-everywhere.apk`, and
`bin/download-link /mnt/oc-storage/agent-everywhere/agent-everywhere.apk` builds the same
address. Tailscale serves it only in the tailnet, Funnel stays off.

The workflow also builds a signed release App Bundle (`:app:bundleRelease`) and uploads it as
artifact `agent-everywhere-release` (`app/build/outputs/bundle/release/*.aab`). The
`versionCode` comes from the workflow run: `github.run_number * 1000 + github.run_attempt`.
The release build type uses the same fixed keystore and is not minified. `targetSdk` and
`compileSdk` are 36, the API level Google Play requires for new apps since 31 August 2026
(https://developer.android.com/google/play/requirements/target-sdk); Android Gradle plugin
8.9.3 with Gradle 8.11.1 carries that. Debug APK builds stay as they are for sideloading.

### Android Auto launcher

Android Auto only lists a templated app (Car App Library) in the car launcher when the
install is trusted. The "Allow unknown sources" developer option does not apply to apps
built with the Car App Library; Google documents this at
https://developer.android.com/training/cars/testing. A sideloaded APK (`adb install` or the
8446 download) therefore gives no app icon on a normal car head unit; the validator logs
`Package DENIED; failed all other checks` for `template` / `MESSAGING` apps.

Two paths to the car:

- Play internal testing track (official): upload the signed build for
  `de.hohlbein.agenteverywhere` to the Play Console with the fixed keystore, add the
  phone's Google account as tester, install through the Play Store. Templated messaging
  apps are allowed on internal and closed testing tracks
  (https://developer.android.com/training/cars/communication/templated-messaging).
- Developer head unit: AAWireless in developer mode, or the Desktop Head Unit for tests on
  the computer (see below).

The manifest side is already in place: `car` merges `AgentEverywhereCarAppService`,
category `androidx.car.app.category.MESSAGING`, `minCarApiLevel` 7 and
`res/xml/automotive_app_desc.xml` (`notification`, `template`) into the APK.

### Play internal testing track

Official path for the car launcher. The build side is in the repo; creating the Play Console
account and the app is manual.

1. Play Console account (personal, one-time US$25 registration fee, identity verification):
   https://play.google.com/console/signup and
   https://support.google.com/googleplay/android-developer/answer/14659200. The closed-test
   rule (12 testers, 14 days) applies only to production, not to internal testing
   (https://support.google.com/googleplay/android-developer/answer/14151465).
2. Create the app (`de.hohlbein.agenteverywhere`, name Agent Everywhere, free) and add the
   Android Auto form factor under Advanced settings.
3. Run the `android` workflow and download artifact `agent-everywhere-release`:
   `gh run download --repo Chris-1995/agent-everywhere --name agent-everywhere-release --dir ~/agent-everywhere-aab`.
4. Test and release > Testing > Internal testing: create an email list with the phone's
   Google account, create a new release, choose Play App Signing (Google-generated app
   signing key; the fixed keystore is the upload key), upload the `.aab`, add release notes
   and roll out to internal testing. Internal testing has no car review.
5. Copy the opt-in link from the Testers tab, open it on the phone signed in with that
   Google account, join the test and install Agent Everywhere from the Play Store. Remove
   the old sideloaded install first; the Play build is signed with Google's app signing key.
6. The Play install counts as a trusted source for Android Auto, so the icon appears in the
   car launcher. Templated messaging apps may only use internal and closed testing tracks,
   not open testing or production
   (https://developer.android.com/training/cars/communication/templated-messaging).

Later uploads need a higher `versionCode`; the workflow derives it from the run number, so
run the workflow for each upload.

### State (2026-12-18)

What is set up and what has not run yet:

- Keystore generated at `/mnt/oc-storage/keystore/android.jks` with the password in
  `/mnt/oc-storage/keystore/password`; the four Actions secrets are set.
- `adb` is installed on the Pi; `tailscale serve` on port 8446 points at
  `/mnt/oc-storage/agent-everywhere`; `bin/download-link` has the 8446 route.
- The workflow has not run for this change (the branch is not pushed), no artifact has been
  downloaded, and no phone was attached (`adb devices` listed none). So the signed APK, the
  install over USB and a repeat install over the old app are still unverified. The first
  push to `main` has to confirm them and this note gets updated.

## Services on the machine

| Service | Port | Purpose |
|---|---|---|
| opencode | 49374 | agent, sessions, tools |
| lavish | 4387 | review surfaces |
| bridge | 8787 | this project |

## Checking

```bash
python3 -m py_compile bridge.py
python3 -m unittest discover -s tests -v
```

## Android Auto emulator job

`.github/workflows/android-auto.yml` job `car-e2e` runs the Android Auto head-unit path on a
GitHub-hosted Pixel 6 emulator (API 35, `google_apis_playstore`, `x86_64`) after `debug`.
The job installs the pinned Android Auto 18.2.6646 x86_64 bundle from APKMirror at
runtime, the debug app APK from artifact `agent-everywhere-debug`, and Google's Desktop
Head Unit (`sdkmanager "extras;google;auto"`). It provisions Android Auto through the
emulator's settings UI (developer mode, Unknown sources, Start head unit server,
notification listener), connects the headless DHU over port 5277, accepts the onboarding
screen on the throwaway emulator, and uploads DHU screenshots, UI dumps, `logcat` and the
fake bridge request log as artifact `car-e2e-results`.

Download the results of a run:

```bash
gh run download --repo Chris-1995/agent-everywhere --name car-e2e-results --dir ~/car-e2e-results
```

The job uses `build/outputs/car-e2e/` in the workflow workspace. The fake bridge runs on
`127.0.0.1:8765`; the emulator reaches it through `adb reverse tcp:8765 tcp:8765`, and
the debug app reads the override from the global setting `ae_debug_bridge_url`. Release
builds ignore that setting and keep `DEFAULT_BRIDGE_URL`.

The APKMirror mirror and Android Auto layout can change; the Android Auto release URL and
`apkmirror-dl` commit are pinned in `.github/scripts/car-fetch-android-auto.sh` and the
workflow. The job accepts Android Auto's onboarding terms only inside the CI emulator.
For manual DHU work on a developer computer, see the steps above (SDK package
`extras;google;auto`, Android Auto developer mode, Start head unit server, `adb forward
tcp:5277 tcp:5277`, `desktop-head-unit`).
