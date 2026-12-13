#!/usr/bin/env bash
set -Eeuo pipefail

diagnostics="${RUNNER_TEMP:-.}/android-emulator-diagnostics"
mkdir -p "$diagnostics"
status=0

./gradlew --no-parallel \
  testDevDebugUnitTest \
  assembleDevDebug \
  connectedDevDebugAndroidTest || status=$?

# Exercise the launchable activity outside the test runner too. This catches a
# process that dies shortly after a successful test finish.
apk="$(find app/build/outputs/apk/dev/debug -type f -name '*.apk' -print | sort | head -n 1)"
if [[ -z "$apk" ]]; then
  echo "No assembled dev APK was found for the startup smoke check" >> "$diagnostics/startup-failure.txt"
  status=1
else
  adb install -r "$apk" > "$diagnostics/install.txt" || status=$?
fi
adb shell am force-stop "$ANDROID_PACKAGE" || true
adb shell am start -W -n "$ANDROID_PACKAGE/$ANDROID_ACTIVITY" > "$diagnostics/launch.txt" || status=$?
sleep 5
if ! adb shell pidof "$ANDROID_PACKAGE" >/dev/null; then
  echo "Application process is not running after startup" >> "$diagnostics/startup-failure.txt"
  status=1
fi

adb logcat -d -v threadtime > "$diagnostics/logcat.txt" || true
adb exec-out screencap -p > "$diagnostics/emulator.png" || true
grep -E 'FATAL EXCEPTION|AndroidRuntime|(^|[[:space:]])(Exception|Error)(:|[[:space:]])|Caused by:' \
  "$diagnostics/logcat.txt" > "$diagnostics/runtime-exceptions.txt" || true

exit "$status"
