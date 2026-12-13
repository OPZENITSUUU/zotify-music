#!/usr/bin/env bash
set -Eeuo pipefail
DIAG_DIR="$RUNNER_TEMP/android-emulator-diagnostics"
mkdir -p "$DIAG_DIR"

collect_diagnostics() {
  result=$?
  set +e
  adb logcat -d -v threadtime > "$DIAG_DIR/logcat-full.txt" 2>&1
  adb shell dumpsys activity activities > "$DIAG_DIR/activity-state.txt" 2>&1
  adb shell dumpsys package com.dev.zotifymusic.player > "$DIAG_DIR/app-package-state.txt" 2>&1
  adb shell dumpsys package com.zotifymusic.player > "$DIAG_DIR/release-package-state.txt" 2>&1
  adb exec-out screencap -p > "$DIAG_DIR/emulator-screenshot.png" 2>/dev/null
  printf 'exit_code=%s\n' "$result" > "$DIAG_DIR/workflow-exit-status.txt"
}
trap collect_diagnostics EXIT

adb wait-for-device
boot_completed="$(adb shell getprop sys.boot_completed | tr -d '\r')"
if [[ "$boot_completed" != "1" ]]; then
  echo "::error::Android emulator did not report boot completion."
  exit 1
fi
api_level="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
echo "$api_level" | tee "$DIAG_DIR/emulator-api-level.txt"
if [[ "$api_level" != "35" ]]; then
  echo "::error::Expected Android API 35, received API $api_level."
  exit 1
fi

adb shell input keyevent 82 || true
adb logcat -c

echo "::group::Android unit tests"
./gradlew --no-parallel testDevDebugUnitTest
echo "::endgroup::"

echo "::group::DevDebug APK assembly"
./gradlew --no-parallel assembleDevDebug
DEV_APK="$(find app/build/outputs/apk/dev/debug -maxdepth 1 -type f -name 'app-dev-universal-debug.apk' -print -quit)"
if [[ -z "$DEV_APK" ]]; then
  DEV_APK="$(find app/build/outputs/apk/dev/debug -maxdepth 1 -type f -name 'app-dev-x86_64-debug.apk' -print -quit)"
fi
if [[ -z "$DEV_APK" ]]; then
  echo "::error::assembleDevDebug did not produce an APK."
  exit 1
fi
echo "::endgroup::"

echo "::group::Connected Android instrumentation tests"
./gradlew --no-parallel connectedDevDebugAndroidTest
echo "::endgroup::"

echo "::group::Minified APK Discord JNI callback regression check"
./gradlew --no-parallel assembleDevBenchmark
BENCHMARK_APK="$(find app/build/outputs/apk/dev/benchmark -maxdepth 1 -type f -name 'app-dev-universal-benchmark.apk' -print -quit)"
if [[ -z "$BENCHMARK_APK" ]]; then
  BENCHMARK_APK="$(find app/build/outputs/apk/dev/benchmark -maxdepth 1 -type f -name 'app-dev-x86_64-benchmark.apk' -print -quit)"
fi
if [[ -z "$BENCHMARK_APK" ]]; then
  echo "::error::assembleDevBenchmark did not produce a minified APK."
  exit 1
fi
python3 .github/scripts/assert_apk_dex_classes.py "$BENCHMARK_APK" \
  com.discord.socialsdk.DiscordSocialSdkInit \
  com.discord.socialsdk.AuthenticationClientCallback \
  | tee "$DIAG_DIR/dev-benchmark-discord-jni-classes.txt"
echo "::endgroup::"

APP_ID="com.dev.zotifymusic.player"
ACTIVITY="$APP_ID/com.music.bitchord.MainActivity"
adb install -r "$DEV_APK" | tee "$DIAG_DIR/dev-apk-install.txt"
dev_badging="$("$ANDROID_HOME/build-tools/35.0.0/aapt" dump badging "$DEV_APK")"
printf '%s\n' "$dev_badging" > "$DIAG_DIR/dev-apk-badging.txt"
grep -F "package: name='$APP_ID'" <<< "$dev_badging"
grep -F "versionName='1.11.29'" <<< "$dev_badging"
adb shell am force-stop "$APP_ID"
adb logcat -c
adb shell am start -W -n "$ACTIVITY" | tee "$DIAG_DIR/dev-startup-launch.txt"
grep -Fq 'Status: ok' "$DIAG_DIR/dev-startup-launch.txt"

app_pid=""
for attempt in $(seq 1 25); do
  app_pid="$(adb shell pidof "$APP_ID" 2>/dev/null | tr -d '\r' || true)"
  [[ -n "$app_pid" ]] && break
  sleep 1
done
if [[ -z "$app_pid" ]]; then
  echo "::error::Zotify Music process did not remain alive after MainActivity launch."
  exit 1
fi

sleep 8
app_pid_after_wait="$(adb shell pidof "$APP_ID" 2>/dev/null | tr -d '\r' || true)"
if [[ -z "$app_pid_after_wait" ]]; then
  echo "::error::Zotify Music exited during the startup stability window."
  exit 1
fi
printf 'package=%s\npid_initial=%s\npid_after_8s=%s\n' \
  "$APP_ID" "$app_pid" "$app_pid_after_wait" > "$DIAG_DIR/dev-startup-process-state.txt"

adb shell dumpsys activity activities > "$DIAG_DIR/dev-startup-activity-state.txt"
if ! grep -Fq "$ACTIVITY" "$DIAG_DIR/dev-startup-activity-state.txt"; then
  echo "::error::MainActivity is not present in the active Android activity state."
  exit 1
fi

adb logcat -d -v threadtime > "$DIAG_DIR/dev-startup-logcat.txt"
grep -E -i 'AndroidRuntime|FATAL EXCEPTION|Fatal signal|Process: com\.dev\.zotifymusic\.player' \
  "$DIAG_DIR/dev-startup-logcat.txt" > "$DIAG_DIR/dev-runtime-exceptions.txt" || true
if grep -E -A15 -B3 'FATAL EXCEPTION|Fatal signal' "$DIAG_DIR/dev-startup-logcat.txt" \
    | grep -Fq "$APP_ID"; then
  echo "::error::A fatal Android runtime exception was recorded for Zotify Music."
  exit 1
fi

adb exec-out screencap -p > "$DIAG_DIR/dev-startup-screenshot.png"
test -s "$DIAG_DIR/dev-startup-screenshot.png"
echo "Dev startup smoke test passed: pid=$app_pid_after_wait, activity=$ACTIVITY, API=$api_level"

echo "::group::Download, verify, install, and launch the exact v1.11.29 release APK"
RELEASE_APK="$RUNNER_TEMP/Zotify.Music-v1.11.29.apk"
RELEASE_URL="https://github.com/OPZENITSUUU/zotify-music/releases/download/v1.11.29/Zotify.Music.apk"
curl --fail --location --silent --show-error "$RELEASE_URL" --output "$RELEASE_APK"
printf '%s  %s\n' \
  '6306919698f8d0dee8513212ee0dd21724f3e9e6f871acd150dc0240b2118a50' \
  "$RELEASE_APK" | sha256sum --check | tee "$DIAG_DIR/release-apk-checksum.txt"
echo "Official v1.11.29 APK SHA-256 verified."
release_badging="$("$ANDROID_HOME/build-tools/35.0.0/aapt" dump badging "$RELEASE_APK")"
printf '%s\n' "$release_badging" > "$DIAG_DIR/release-apk-badging.txt"
grep -F "package: name='com.zotifymusic.player'" <<< "$release_badging"
grep -F "versionName='1.11.29'" <<< "$release_badging"
grep -F "versionCode='63'" <<< "$release_badging"
adb install "$RELEASE_APK" | tee "$DIAG_DIR/release-apk-install.txt"

RELEASE_APP_ID="com.zotifymusic.player"
RELEASE_ACTIVITY="$RELEASE_APP_ID/com.music.bitchord.MainActivity"
adb shell am force-stop "$RELEASE_APP_ID"
adb logcat -c
adb shell am start -W -n "$RELEASE_ACTIVITY" | tee "$DIAG_DIR/release-startup-launch.txt"
grep -Fq 'Status: ok' "$DIAG_DIR/release-startup-launch.txt"
release_pid=""
for attempt in $(seq 1 25); do
  release_pid="$(adb shell pidof "$RELEASE_APP_ID" 2>/dev/null | tr -d '\r' || true)"
  [[ -n "$release_pid" ]] && break
  sleep 1
done
if [[ -z "$release_pid" ]]; then
  echo "::error::The official v1.11.29 release process did not remain alive after launch."
  exit 1
fi
sleep 8
release_pid_after_wait="$(adb shell pidof "$RELEASE_APP_ID" 2>/dev/null | tr -d '\r' || true)"
if [[ -z "$release_pid_after_wait" ]]; then
  echo "::error::The official v1.11.29 release process exited during the startup stability window."
  exit 1
fi
printf 'package=%s\npid_initial=%s\npid_after_8s=%s\n' \
  "$RELEASE_APP_ID" "$release_pid" "$release_pid_after_wait" > "$DIAG_DIR/release-startup-process-state.txt"
adb shell dumpsys activity activities > "$DIAG_DIR/release-startup-activity-state.txt"
if ! grep -Fq "$RELEASE_ACTIVITY" "$DIAG_DIR/release-startup-activity-state.txt"; then
  echo "::error::MainActivity is not present in the active state for the official release APK."
  exit 1
fi
adb logcat -d -v threadtime > "$DIAG_DIR/release-startup-logcat.txt"
grep -E -i 'AndroidRuntime|FATAL EXCEPTION|Fatal signal|Process: com\.zotifymusic\.player' \
  "$DIAG_DIR/release-startup-logcat.txt" > "$DIAG_DIR/release-runtime-exceptions.txt" || true
if grep -E -A15 -B3 'FATAL EXCEPTION|Fatal signal' "$DIAG_DIR/release-startup-logcat.txt" \
    | grep -Fq "$RELEASE_APP_ID"; then
  echo "::error::A fatal Android runtime exception was recorded for the official release APK."
  exit 1
fi
adb exec-out screencap -p > "$DIAG_DIR/release-startup-screenshot.png"
test -s "$DIAG_DIR/release-startup-screenshot.png"
echo "Official release startup passed: pid=$release_pid_after_wait, activity=$RELEASE_ACTIVITY, API=$api_level"
echo "::endgroup::"
