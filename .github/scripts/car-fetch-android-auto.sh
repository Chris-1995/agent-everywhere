#!/usr/bin/env bash
# Fetch a pinned Android Auto release from APKMirror and extract the splits needed by
# the x86_64 Play emulator used in the car E2E job.
set -euo pipefail

TOOL="${1:-apkmirror-dl}"
RELEASE_URL="https://www.apkmirror.com/apk/google-inc/android-auto/android-auto-18-2-6646-release/"
OUT_DIR="build/android-auto"
APK_DIR="build/android-auto-apks"

mkdir -p "$OUT_DIR" "$APK_DIR"
rm -f "$OUT_DIR"/*.apkm "$OUT_DIR"/*.apk

echo "Fetching Android Auto variants from $RELEASE_URL"
ok=0
for attempt in 1 2 3 4; do
  if "$TOOL" info "$RELEASE_URL" --json > build/android-auto-info.json && test -s build/android-auto-info.json; then
    ok=1
    break
  fi
  echo "APKMirror info attempt $attempt failed; retrying" >&2
  sleep $((attempt * 10))
done
test "$ok" = 1
INDEX="$(python3 - <<'PY'
import json
variants = json.load(open("build/android-auto-info.json"))["variants"]
for i, variant in enumerate(variants):
    if variant.get("arch") == "x86_64" and variant.get("kind") == "BUNDLE" and "#disqus" not in variant.get("url", ""):
        print(i)
        break
else:
    raise SystemExit("no x86_64 bundle variant found")
PY
)"
echo "Using variant index $INDEX"
ok=0
for attempt in 1 2 3 4; do
  if "$TOOL" download "$RELEASE_URL" -i "$INDEX" -o "$OUT_DIR"; then
    ok=1
    break
  fi
  echo "APKMirror download attempt $attempt failed; retrying" >&2
  sleep $((attempt * 10))
done
test "$ok" = 1

APKM="$(find "$OUT_DIR" -maxdepth 1 -name '*.apkm' -print -quit)"
test -n "$APKM"
unzip -q -o "$APKM" base.apk split_config.x86_64.apk split_config.xxhdpi.apk split_config.en.apk -d "$APK_DIR"
ls -lh "$APK_DIR"
