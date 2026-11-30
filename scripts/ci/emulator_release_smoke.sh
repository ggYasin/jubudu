#!/usr/bin/env bash
# A8: installs the RELEASE APK (R8 applied) on the running emulator and launches it. A crash on start (missing keep rule,
# reflection broken by shrinking) fails the job. Usage: emulator_release_smoke.sh path/to/Jubudu.apk
set -u
apk="$1"
adb install -r "$apk" || { echo "install failed"; exit 1; }
adb logcat -c
adb shell monkey -p app.jubudu -c android.intent.category.LAUNCHER 1 || { echo "launch failed"; exit 1; }
sleep 20
if ! adb shell pidof app.jubudu > /dev/null; then
  echo "the release app is not running after launch"
  adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime" | head -40
  exit 1
fi
if adb logcat -d | grep -q "FATAL EXCEPTION"; then
  adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -60
  exit 1
fi
echo "release smoke OK"
