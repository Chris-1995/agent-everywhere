# Operations

## Bridge

```bash
python3 bridge.py --port 8787
```

State lives under `~/.local/share/agent-everywhere/`, overridable with
`AGENT_EVERYWHERE_STATE`. There is one JSON file per session with the context card.

Calls:

```bash
curl localhost:8787/health
curl "localhost:8787/sessions?limit=10"
curl -X POST localhost:8787/sessions -d '{"title":"question on the treadmill","channel":"notebook"}'
curl -X POST localhost:8787/sessions/<id>/say -d '{"text":"What was in the nightly run yesterday?"}'
curl localhost:8787/sessions/<id>/channel
curl -X POST localhost:8787/sessions/<id>/channel -d '{"channel":"car"}'
curl -X DELETE localhost:8787/sessions/<id>
```

## Access from outside

The bridge listens on `127.0.0.1` only. For the phone it comes to the edge through Tailscale:

```bash
tailscale serve --bg --https 8443 http://127.0.0.1:8787
```

That makes it reachable inside the tailnet at `https://opencode-server.tail310833.ts.net:8443`
and not on the open internet. Funnel stays off.

## Android APK

The Pi cannot build Android. `.github/workflows/android.yml` builds the debug APK on GitHub
Actions and signs it with one fixed keystore, so every build installs over the previous one.

### Keystore and secrets (once)

Generate the keystore on the Pi and keep it out of the repository:

```bash
mkdir -p ~/.config/agent-everywhere
keytool -genkeypair -v \
  -keystore ~/.config/agent-everywhere/android.jks \
  -alias agent-everywhere \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Agent Everywhere"
```

Store the keystore and its passwords in the repository's GitHub Actions secrets:

```bash
base64 -w0 ~/.config/agent-everywhere/android.jks \
  | gh secret set ANDROID_KEYSTORE_BASE64 --repo Chris-1995/agent-everywhere
gh secret set ANDROID_KEYSTORE_PASSWORD --repo Chris-1995/agent-everywhere
gh secret set ANDROID_KEY_ALIAS --repo Chris-1995/agent-everywhere   # agent-everywhere
gh secret set ANDROID_KEY_PASSWORD --repo Chris-1995/agent-everywhere
```

The workflow fails when one of them is missing. The Gradle build reads them through
`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.

### Get the APK onto the phone

The workflow uploads the artifact `agent-everywhere-debug` with `app-debug.apk`. Download it
on the Pi:

```bash
gh run download --repo Chris-1995/agent-everywhere \
  --name agent-everywhere-debug --dir ~/agent-everywhere-apk
```

With the phone on Pi USB and USB debugging enabled, install over the old app:

```bash
adb install -r ~/agent-everywhere-apk/app-debug.apk
```

`-r` keeps the app data. A `INSTALL_FAILED_UPDATE_INCOMPATIBLE` error means the installed
APK came from a different key; remove it once with
`adb uninstall de.hohlbein.agenteverywhere` and install again.

For download inside the tailnet, copy the APK to the served folder:

```bash
sudo mkdir -p /mnt/oc-storage/apk
cp ~/agent-everywhere-apk/app-debug.apk /mnt/oc-storage/apk/agent-everywhere-debug.apk
sudo tailscale serve --bg --https=8446 /mnt/oc-storage/apk
```

Then it is reachable at
`https://opencode-server.tail310833.ts.net:8446/agent-everywhere-debug.apk`. The same
tailscale setup serves it only in the tailnet, Funnel stays off.

A later release build is prepared in `app/build.gradle.kts` (release build type uses the
same signing config); the workflow then needs a matching `:app:assembleRelease` step and the
artifact path `app/build/outputs/apk/release/app-release.apk`.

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
