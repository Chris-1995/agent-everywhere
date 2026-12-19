#!/usr/bin/env bash
set +e

out="build/outputs/phone-e2e"
mkdir -p "$out/screenshots"
adb logcat -c
gradle :app:connectedDebugAndroidTest --no-daemon
status=$?
adb shell 'run-as de.hohlbein.agenteverywhere ls files/screenshots' \
  > "$out/screenshots.txt" 2>/dev/null || true
while IFS= read -r shot; do
  [ -n "$shot" ] || continue
  adb exec-out run-as de.hohlbein.agenteverywhere cat "files/screenshots/$shot" \
    > "$out/screenshots/$shot" || true
done < "$out/screenshots.txt"
adb logcat -d > "$out/logcat.txt" || true
ls -la "$out/screenshots"
exit "$status"
