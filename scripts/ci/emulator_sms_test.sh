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

# 1. A real SMS through the platform: provider write happens (providerRow=true).
adb emu sms send 5551230001 "jubudu emulator test"
if ! wait_for 'ingested .*providerRow=true' 90; then
  echo "FAIL: the real SMS was not ingested with a provider row" >&2
  adb logcat -d -s SmsReceiver:V InjectSms:V >&2 || true
  exit 1
fi
echo "OK: real SMS ingested"

# 2. An injected SMS (provider write off by default): providerRow=false.
body=$(printf 'injected test message' | base64 | tr -d '\n')
adb shell am broadcast -n "$package/app.jubudu.debug.InjectSmsReceiver" \
  -a app.jubudu.debug.INJECT_SMS --es sender TESTSENDER --es body_b64 "$body" --ez write_provider false
if ! wait_for 'ingested .*providerRow=false' 60; then
  echo "FAIL: the injected SMS was not ingested" >&2
  adb logcat -d -s SmsReceiver:V InjectSms:V >&2 || true
  exit 1
fi
echo "OK: injected SMS ingested"
