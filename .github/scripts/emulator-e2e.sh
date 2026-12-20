#!/usr/bin/env bash
set +e

out="build/outputs/phone-e2e"
mkdir -p "$out"
adb shell 'rm -rf /data/local/tmp/agenteverywhere-e2e'
# Launcher ANR dialogs steal window focus, and Android denies clipboard reads without focus.
adb shell settings put global hide_error_dialogs 1
adb logcat -c
gradle :app:connectedDebugAndroidTest --no-daemon
status=$?
adb pull /data/local/tmp/agenteverywhere-e2e "$out/screenshots" || true
adb logcat -d > "$out/logcat.txt" || true
find "$out/screenshots" -type f -printf '%f %k KB\n' 2>/dev/null || true
exit "$status"
