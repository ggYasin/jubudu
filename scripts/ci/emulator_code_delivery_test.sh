#!/usr/bin/env bash
# Runs on a booted emulator after emulator_sms_test.sh (the debug build is the default SMS app).
# Code delivery scenarios (WO m3-01): for each "When a code arrives" mode, inject one invented
# code message through the debug entry and assert, from the outside:
#   - the router's effect line in logcat (tag Router, never the code itself): copy / markRead / notify order;
#   - the notification in `dumpsys notification` (the code notification shows the code with spaced digits);
#   - the read flag in the phone's SMS store (content://sms) for the mark-read scenario.
# The clipboard CONTENT is not asserted: from Android 10 only the focused app or the default
# keyboard may read it, and adb cannot; the effect line proves the copy was requested.
set -euo pipefail

cd "$(dirname "$0")/../.."
package=app.jubudu.debug
adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS || true

set_code_settings() { # <extras...>
  adb shell am broadcast -n "$package/app.jubudu.debug.CodeSettingsReceiver" -a app.jubudu.debug.SET_CODE_SETTINGS "$@" > /dev/null
  sleep 2
}

inject() { # <sender> <body>
  local body
  body=$(printf '%s' "$2" | base64 | tr -d '\n')
  adb shell am broadcast -n "$package/app.jubudu.debug.InjectSmsReceiver" \
    -a app.jubudu.debug.INJECT_SMS --es sender "$1" --es body_b64 "$body" --ez write_provider true > /dev/null
}

# The effects the router ran since the log was cleared, in order, e.g. "COPY,MARK_READ,NOTIFY".
effects_seen() {
  adb logcat -d -s Router:I | tr -d '\r' | sed -n 's/.*code effect.* effect=\([A-Z_]*\).*/\1/p' | paste -sd, -
}

wait_for_effects() { # <exact effects list> <seconds>
  local deadline=$((SECONDS + $2))
  while [ "$SECONDS" -lt "$deadline" ]; do
    if [ "$(effects_seen)" = "$1" ]; then return 0; fi
    sleep 2
  done
  return 1
}

spaced() { echo "$1" | sed 's/./& /g; s/ $//'; }

shade() { adb shell dumpsys notification --noredact | tr -d '\r'; }

read_flag() { # <marker> -> the read column of the provider row
  adb shell "content query --uri content://sms --projection read --where \"body LIKE '%$1%'\"" | tr -d '\r' | sed -n 's/.*read=\([01]\).*/\1/p' | sed -n 1p
}

scenario() { # <name> <code> <effects list> <expect code notification yes|no> <mark_read 0|1>
  local name=$1 code=$2 effects=$3 expect_notif=$4 mark=$5
  adb logcat -c
  inject TESTBANK "$code is your one-time code for login. Do not share it with anyone."
  if ! wait_for_effects "$effects" 60; then
    echo "FAIL [$name]: expected effects $effects" >&2
    echo "saw: $(effects_seen)" >&2
    adb logcat -d -s Router:V InjectSms:V >&2 || true
    exit 1
  fi
  sleep 3
  local has_notif=no
  # Captured first: `grep -q` on a pipe under pipefail would report failure through SIGPIPE.
  local dump
  dump=$(shade)
  if grep -q "$(spaced "$code")" <<< "$dump"; then has_notif=yes; fi
  if [ "$has_notif" != "$expect_notif" ]; then
    echo "FAIL [$name]: code notification present=$has_notif, expected $expect_notif" >&2
    echo "--- notifications of the app (invented test content only) ---" >&2
    shade | grep -E "pkg=$package|android.title|android.text|channel|importance" | head -40 >&2 || true
    adb shell cmd notification get_approved_listeners >&2 || true
    adb shell dumpsys package "$package" | grep -E "POST_NOTIFICATIONS" >&2 || true
    adb logcat -d -s Router:V NotificationService:W >&2 || true
    exit 1
  fi
  local flag
  flag=$(read_flag "$code")
  if [ "$mark" = 1 ] && [ "$flag" != 1 ]; then
    echo "FAIL [$name]: expected the phone's read flag to be 1, got '${flag:-none}'" >&2
    exit 1
  fi
  if [ "$mark" = 0 ] && [ "$flag" = 1 ]; then
    echo "FAIL [$name]: the message must stay unread in the phone's SMS store" >&2
    exit 1
  fi
  echo "OK [$name]"
}

# The contacts permission is not granted on this image, so the sender counts as not a contact.
set_code_settings --es mode COPY_AND_NOTIFY --ez never_contacts true --ez mark_read false
scenario copy-and-notify 482913 'COPY,NOTIFY' yes 0

set_code_settings --es mode COPY_SILENT
scenario copy-silently 517204 'COPY,NOTIFY' no 0

set_code_settings --es mode POPUP
scenario popup-falls-back-to-heads-up 630871 'NOTIFY,POPUP' yes 0

set_code_settings --es mode OFF
scenario off 749306 'NOTIFY' no 0

set_code_settings --es mode COPY_AND_NOTIFY --ez mark_read true
scenario mark-read 958127 'COPY,MARK_READ,NOTIFY' yes 1

echo "OK: code delivery scenarios"
