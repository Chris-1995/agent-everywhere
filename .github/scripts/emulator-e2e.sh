#!/usr/bin/env bash
set +e

out="build/outputs/phone-e2e"
mkdir -p "$out"
adb shell 'rm -rf /data/local/tmp/agenteverywhere-e2e'
# A launcher ANR dialog from boot steals window focus, so clipboard reads fail
# with "application is not in focus". Hide later error dialogs and close the open one.
adb shell settings put global hide_error_dialogs 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1
adb logcat -c
gradle :app:connectedDebugAndroidTest --no-daemon
status=$?
adb pull /data/local/tmp/agenteverywhere-e2e "$out/screenshots" || true
adb logcat -d > "$out/logcat.txt" || true
find "$out/screenshots" -type f -printf '%f %k KB\n' 2>/dev/null || true
exit "$status"
