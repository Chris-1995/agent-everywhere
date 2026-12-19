#!/usr/bin/env bash
set +e

out="build/outputs/phone-e2e"
mkdir -p "$out/screenshots"
adb logcat -c
gradle :app:connectedDebugAndroidTest --no-daemon
status=$?
adb shell 'ls /sdcard/Android/data/de.hohlbein.agenteverywhere/files/screenshots/*.png' \
  > "$out/screenshots.txt" 2>/dev/null || true
while IFS= read -r shot; do
  [ -n "$shot" ] && adb pull "$shot" "$out/screenshots/" || true
done < "$out/screenshots.txt"
adb logcat -d > "$out/logcat.txt" || true
ls -la "$out/screenshots"
exit "$status"
