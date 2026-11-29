#!/usr/bin/env bash
# Runs on a booted emulator (see .github/workflows/emulator.yml).
# With an androidTest source set: runs the instrumented tests.
# Without one: installs the debug APK, starts the main activity and saves a
# screenshot to build/emulator/screenshot.png.
# It is a script file because the emulator runner action executes every line of
# its `script` input in a separate shell.
set -euo pipefail

cd "$(dirname "$0")/../.."

if [ -d app/src/androidTest ]; then
  ./gradlew connectedDebugAndroidTest
  exit 0
fi

package=app.jubudu
apk=app/build/outputs/apk/debug/Jubudu-debug.apk
out=build/emulator
mkdir -p "$out"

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
