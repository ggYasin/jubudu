#!/usr/bin/env bash
# Runs on a booted emulator (see .github/workflows/emulator.yml).
# With an androidTest source set: runs the instrumented tests.
# Without one: installs the debug APK, starts the main activity and saves a
# screenshot to build/emulator/screenshot.png.
# It is a script file because the emulator runner action executes every line of
# its `script` input in a separate shell.
set -euo pipefail

cd "$(dirname "$0")/../.."

# Incoming-SMS check: real and injected message reach the pipeline.
# The SMS role (cmd role) exists from API 29, so other API levels skip it.
if [ "${EMULATOR_API_LEVEL:-34}" = "34" ]; then
  bash scripts/ci/emulator_sms_test.sh
  bash scripts/ci/emulator_code_delivery_test.sh
fi

if [ -d app/src/androidTest ]; then
  mkdir -p build/emulator
  adb logcat -c || true # can fail right after boot on older images
  status=0
  # On other API levels (manual or nightly runs) only the regex facts, the pack pattern tests, the pack loader test, the code extractor fixtures and the spam decision fixtures run.
  only=()
  if [ "${EMULATOR_API_LEVEL:-34}" != "34" ]; then
    only=(-Pandroid.testInstrumentationRunnerArguments.class=app.jubudu.RegexEngineFactsTest,app.jubudu.domain.iranrules.PackPatternsAndroidTest,app.jubudu.domain.iranrules.IranPackLoaderAndroidTest,app.jubudu.domain.iranrules.IranCodeExtractorAndroidTest,app.jubudu.domain.iranrules.IranDecisionFixturesAndroidTest)
  fi
  ./gradlew connectedDebugAndroidTest "${only[@]}" || status=$?
  adb logcat -d -s JubuduFacts:I > build/emulator/facts-logcat.txt || true
  grep IRAN_PACK_LOAD build/emulator/facts-logcat.txt || true # the pack load time (WO rp-02), visible in the run log
  grep IRAN_DECIDER_TIME build/emulator/facts-logcat.txt || true # per-message decider time (WO rp-04)
  exit "$status"
fi

apk=app/build/outputs/apk/debug/Jubudu-debug.apk
out=build/emulator
mkdir -p "$out"

# The debug build has its own application id, so it is read from the APK with
# the newest aapt2 of the SDK; without aapt2 the known debug id is used.
package=app.jubudu.debug
aapt2=$(find "${ANDROID_HOME:-/nonexistent}/build-tools" -name aapt2 -type f 2>/dev/null |
  sort -V | tail -n 1) || true
if [ -n "$aapt2" ]; then
  package=$("$aapt2" dump packagename "$apk" | tr -d '\r')
else
  echo "aapt2 not found, assuming package $package"
fi
echo "Package: $package"

adb install -r "$apk"

# Ask the device for the launcher activity instead of hard-coding the class.
activity=$(adb shell cmd package resolve-activity --brief \
  -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$package" |
  tr -d '\r' | tail -n 1)
echo "Main activity: $activity"

# `am start` can exit 0 on failure, so its report is checked.
result=$(adb shell am start -W -n "$activity" | tr -d '\r')
echo "$result"
grep -q '^Status: ok' <<< "$result"

sleep 10
adb exec-out screencap -p > "$out/screenshot.png"
test -s "$out/screenshot.png"

# The app must still be running (it did not crash after starting).
adb shell pidof "$package"
