#!/usr/bin/env bash
# Runs on a booted emulator, called by scripts/ci/emulator_test.sh.
# Makes the debug build the default SMS app, delivers one real SMS (emulator
# console) and one injected SMS (debug-only receiver), and asserts both reached
# the incoming pipeline. The pipeline logs an "ingested" line (tag SmsReceiver,
# never message content) with providerRow=true when the provider write
# happened (real SMS) and providerRow=false for the injected one.
set -euo pipefail

cd "$(dirname "$0")/../.."

apk=app/build/outputs/apk/debug/Jubudu-debug.apk
package=app.jubudu.debug

adb install -r "$apk"
adb shell cmd role add-role-holder android.app.role.SMS "$package"
holders=$(adb shell cmd role get-role-holders android.app.role.SMS | tr -d '\r')
echo "SMS role holders: $holders"
grep -q "$package" <<< "$holders"

adb logcat -c

wait_for() { # <grep pattern> <seconds>
  local deadline=$((SECONDS + $2))
  while [ "$SECONDS" -lt "$deadline" ]; do
    if adb logcat -d -s SmsReceiver:I | tr -d '\r' | grep -E "$1" > /dev/null; then return 0; fi
    sleep 2
  done
  return 1
}

real_marker=MARKREAL$RANDOM
inj_marker=MARKINJ$RANDOM

# Rows in the phone's SMS store whose body contains a marker.
provider_rows() {
  adb shell "content query --uri content://sms --projection _id --where \"body LIKE '%$1%'\"" |
    tr -d '\r' | grep -c '^Row:' || true
}

# 1. A real SMS through the platform: provider write happens (providerRow=true).
adb root || true
adb wait-for-device
adb emu sms send 5551230001 "jubudu emulator test $real_marker"
if ! wait_for 'ingested .*providerRow=true' 90; then
  echo "FAIL: the real SMS was not ingested with a provider row" >&2
  adb logcat -d -s SmsReceiver:V InjectSms:V >&2 || true
  exit 1
fi
echo "OK: real SMS ingested"

# 2. An injected SMS with NO write_provider extra: the receiver's default
# (no provider write) is what is tested.
body=$(printf 'injected test message %s' "$inj_marker" | base64 | tr -d '\n')
adb shell am broadcast -n "$package/app.jubudu.debug.InjectSmsReceiver" \
  -a app.jubudu.debug.INJECT_SMS --es sender TESTSENDER --es body_b64 "$body"
if ! wait_for 'ingested .*providerRow=false' 60; then
  echo "FAIL: the injected SMS was not ingested" >&2
  adb logcat -d -s SmsReceiver:V InjectSms:V >&2 || true
  exit 1
fi
echo "OK: injected SMS ingested"

# 3. The phone's SMS store: exactly one row for the real SMS, none for the injected one.
real_rows=$(provider_rows "$real_marker")
inj_rows=$(provider_rows "$inj_marker")
echo "Provider rows: real=$real_rows injected=$inj_rows"
if [ "$real_rows" != 1 ] || [ "$inj_rows" != 0 ]; then
  echo "FAIL: expected provider rows real=1 injected=0" >&2
  exit 1
fi
echo "OK: provider store has exactly the real SMS"

# 4. The app database (Room): one row each, when the image has sqlite3.
if adb shell 'command -v sqlite3' | tr -d '\r' | grep -q sqlite3; then
  db=$(adb shell "run-as $package ls databases" | tr -d '\r' | grep -E '\.db$|^[^.]+$' | grep -v -- '-' | head -n 1 || true)
  echo "App database: ${db:-none found}"
  room_rows() {
    adb shell "run-as $package sqlite3 databases/$db \"select count(*) from messages where body like '%$1%'\"" | tr -d '\r'
  }
  if [ -n "$db" ]; then
    r=$(room_rows "$real_marker")
    i=$(room_rows "$inj_marker")
    echo "Room rows: real=$r injected=$i"
    if [ "$r" != 1 ] || [ "$i" != 1 ]; then
      echo "FAIL: expected one Room row each" >&2
      exit 1
    fi
    echo "OK: Room has one row for each"
  fi
else
  echo "NOTE: sqlite3 not available on this image; Room row check skipped (log lines asserted instead)"
fi
