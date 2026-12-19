#!/usr/bin/env bash
set +e

out="build/outputs/phone-e2e"
mkdir -p "$out"
adb shell 'rm -rf /data/local/tmp/agenteverywhere-e2e'
adb logcat -c
gradle :app:connectedDebugAndroidTest --no-daemon
status=$?
adb pull /data/local/tmp/agenteverywhere-e2e "$out/screenshots" || true
adb logcat -d > "$out/logcat.txt" || true
find "$out/screenshots" -type f -printf '%f %k KB\n' 2>/dev/null || true
exit "$status"
