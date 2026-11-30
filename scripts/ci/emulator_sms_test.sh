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

# 5. Backup export: one manual XML backup into the app-private files directory through the
# debug-only trigger, pulled with adb and checked with python3 (root element and record count).
adb logcat -c
adb shell am broadcast -n "$package/app.jubudu.debug.BackupNowReceiver" -a app.jubudu.debug.BACKUP_NOW
deadline=$((SECONDS + 120))
backup_ok=0
while [ "$SECONDS" -lt "$deadline" ]; do
  if adb logcat -d -s BackupNow:I | tr -d '\r' | grep -E 'backup-now done' > /dev/null; then backup_ok=1; break; fi
  if adb logcat -d -s BackupNow:E | tr -d '\r' | grep -E 'backup-now failed' > /dev/null; then break; fi
  sleep 2
done
if [ "$backup_ok" != 1 ]; then
  echo "FAIL: the debug backup did not finish" >&2
  adb logcat -d -s BackupNow:V >&2 || true
  exit 1
fi
files=$(adb shell "run-as $package ls files/debug-backup" | tr -d '\r')
echo "Backup folder: $files"
xml_name=$(grep -E '^jubudu-sms-[0-9]{14}\.xml$' <<< "$files" | head -n 1)
extras_name=$(grep -E '^jubudu-sms-[0-9]{14}\.jubudu-extras\.jsonl$' <<< "$files" | head -n 1)
if [ -z "$xml_name" ] || [ -z "$extras_name" ] || grep -q '\.tmp$' <<< "$files"; then
  echo "FAIL: expected one finished xml and extras file and no temporary file" >&2
  exit 1
fi
mkdir -p build/emulator
adb exec-out "run-as $package cat files/debug-backup/$xml_name" > build/emulator/backup.xml
adb exec-out "run-as $package cat files/debug-backup/$extras_name" > build/emulator/backup.jsonl
python3 - build/emulator/backup.xml build/emulator/backup.jsonl <<'PY'
import sys
import xml.etree.ElementTree as ET

root = ET.parse(sys.argv[1]).getroot()
assert root.tag == "smses", "root element is " + root.tag
records = [e for e in root if e.tag in ("sms", "mms")]
declared = int(root.get("count"))
assert declared == len(records), "count %d but %d records" % (declared, len(records))
assert declared >= 2, "expected at least the two test messages, got %d" % declared
with open(sys.argv[2], encoding="utf-8") as f:
    header = f.readline()
assert "jubudu-extras" in header, "extras header missing"
print("backup parsed: count=%d" % declared)
PY
echo "OK: manual backup parsed"

# 6. The REAL worker path of "Back up now": the debug trigger enqueues the manual BackupWorker (expedited,
# foreground service of type dataSync) against a folder in the app's files. Wait for its own "backup finished"
# log with a timeout, assert the app process survived (an untyped foreground service kills it on Android 14+),
# pull the file and parse it.
adb logcat -c
adb shell am broadcast -n "$package/app.jubudu.debug.BackupNowReceiver" -a app.jubudu.debug.BACKUP_NOW_WORKER
deadline=$((SECONDS + 180))
worker_ok=0
while [ "$SECONDS" -lt "$deadline" ]; do
  if adb logcat -d -s BackupWorker:I | tr -d '\r' | grep -E 'backup finished' > /dev/null; then worker_ok=1; break; fi
  if adb logcat -d -s BackupWorker:W BackupWorker:E | tr -d '\r' | grep -E 'backup failed' > /dev/null; then break; fi
  sleep 3
done
if [ "$worker_ok" != 1 ]; then
  echo "FAIL: the backup worker did not finish" >&2
  adb logcat -d -s BackupWorker:V BackupNow:V AndroidRuntime:E ActivityManager:W >&2 || true
  exit 1
fi
if [ -z "$(adb shell pidof "$package" | tr -d '\r')" ]; then
  echo "FAIL: the app process is gone after the worker backup" >&2
  adb logcat -d -s AndroidRuntime:E ActivityManager:I >&2 || true
  exit 1
fi
if adb logcat -d -s AndroidRuntime:E | grep -q "FATAL EXCEPTION"; then
  echo "FAIL: a crash was logged during the worker backup" >&2
  adb logcat -d -s AndroidRuntime:E >&2 || true
  exit 1
fi
wfiles=$(adb shell "run-as $package ls files/debug-backup-worker" | tr -d '\r')
echo "Worker backup folder: $wfiles"
wxml=$(grep -E '^jubudu-sms-[0-9]{14}\.xml$' <<< "$wfiles" | head -n 1)
wjson=$(grep -E '^jubudu-data-[0-9]{12}\.json$' <<< "$wfiles" | head -n 1)
if [ -z "$wxml" ] || [ -z "$wjson" ] || grep -q '\.tmp$' <<< "$wfiles"; then
  echo "FAIL: expected a finished xml, the data file (jubudu-data) and no temporary file from the worker" >&2
  exit 1
fi
adb exec-out "run-as $package cat files/debug-backup-worker/$wxml" > build/emulator/worker-backup.xml
adb exec-out "run-as $package cat files/debug-backup-worker/$wjson" > build/emulator/worker-backup.json
python3 - build/emulator/worker-backup.xml build/emulator/worker-backup.json <<'PY'
import json
import sys
import xml.etree.ElementTree as ET

root = ET.parse(sys.argv[1]).getroot()
assert root.tag == "smses", "root element is " + root.tag
records = [e for e in root if e.tag in ("sms", "mms")]
declared = int(root.get("count"))
assert declared == len(records) and declared >= 2, "count %d, records %d" % (declared, len(records))
doc = json.load(open(sys.argv[2], encoding="utf-8"))
assert doc.get("format") == "jubudu-data" and "accounts" in doc and "messages" not in doc, "not a data file"
print("worker backup parsed: count=%d" % declared)
PY
echo "OK: worker backup finished, process alive, file parsed"

# 7. Restore (right after the worker backup it restores; the F20 step below does not depend on app rows): hash (date, address, body) of the APP database, wipe the APP database only (debug entry, emulator only,
# never the phone's SMS store), restore the worker's backup, compare counts and hash; then run the restore again
# and expect nothing added (idempotent).
restore_log() { adb logcat -d -s RestoreNow:V | tr -d '\r'; }
restore_wait() {
  local pattern="$1" deadline=$((SECONDS + 180))
  while [ "$SECONDS" -lt "$deadline" ]; do
    if restore_log | grep -E "$pattern" > /dev/null; then return 0; fi
    if restore_log | grep -E 'failed' > /dev/null; then return 1; fi
    sleep 2
  done
  return 1
}
restore_step() {
  adb logcat -c
  # $3 (optional): extra arguments for the broadcast, e.g. the wipe confirmation.
  # shellcheck disable=SC2086
  adb shell am broadcast -n "$package/app.jubudu.debug.RestoreNowReceiver" -a "$1" ${3:-} > /dev/null
  if ! restore_wait "$2"; then
    echo "FAIL: restore step $1 did not finish" >&2
    restore_log >&2
    exit 1
  fi
}
# The phone's own SMS store (the debug app is the default SMS app here): snapshot of its rows before and after.
provider_snapshot() {
  adb shell "content query --uri content://sms --projection date:address:body" | tr -d '\r' | grep '^Row:' |
    sed 's/^Row: [0-9]* //' | sort > "$1"
}
provider_snapshot /tmp/provider_before.txt
provider_before=$(wc -l < /tmp/provider_before.txt)
echo "Phone store rows before: $provider_before"
restore_step app.jubudu.debug.RESTORE_HASH 'db-hash'
before=$(restore_log | grep 'db-hash' | tail -n 1 | sed 's/.*db-hash//')
echo "App database before:$before"
restore_step app.jubudu.debug.RESTORE_WIPE_APP_DB 'wipe done' '--es confirm WIPE_APP_DB'
restore_step app.jubudu.debug.RESTORE_HASH 'db-hash'
wiped=$(restore_log | grep 'db-hash' | tail -n 1 | sed 's/.*db-hash//')
echo "App database after wipe:$wiped"
if ! grep -q 'count=0' <<< "$wiped"; then
  echo "FAIL: the wipe did not empty the app database" >&2
  exit 1
fi
restore_step app.jubudu.debug.RESTORE_NOW 'restore-now done'
restore_log | grep 'restore-now done' | tail -n 1
provider_snapshot /tmp/provider_first.txt
echo "Phone store rows after the first restore: $(wc -l < /tmp/provider_first.txt)"
# Only the app database was wiped, so the phone store holds every message the app had EXCEPT the app-only ones (rows
# the app has and the phone store lacks). The FIRST restore must link everything else and copy only those: if linking
# failed on the real provider (address or date stored in another form), it would copy every message a second time.
app_count=$(sed -n 's/.*count=\([0-9]*\).*/\1/p' <<< "$before" | head -n 1)
# With an empty phone store the check below would hold even if linking were broken (nothing to link): fail instead.
if [ "${provider_before:-0}" -le 0 ]; then
  echo "FAIL: the phone store held no messages before the restore, so the linking check would prove nothing" >&2
  exit 1
fi
expected_new=$((app_count - provider_before))
if [ "$expected_new" -lt 0 ]; then expected_new=0; fi
first_phone=$(restore_log | grep 'restore-now done' | tail -n 1 | sed -n 's/.*phoneStore=\([0-9]*\).*/\1/p')
provider_first_rows=$(wc -l < /tmp/provider_first.txt)
echo "App messages: $app_count, phone store before: $provider_before, expected new rows: $expected_new, written: $first_phone"
if [ "$first_phone" != "$expected_new" ] || [ "$provider_first_rows" != "$((provider_before + expected_new))" ]; then
  echo "FAIL: the first restore wrote $first_phone rows (phone store now $provider_first_rows); expected exactly $expected_new new ones" >&2
  restore_log >&2
  exit 1
fi
if [ "$expected_new" = 0 ] && ! cmp -s /tmp/provider_before.txt /tmp/provider_first.txt; then
  echo "FAIL: the first restore changed the phone's SMS store although it already held every message" >&2
  exit 1
fi
echo "OK: the first restore linked what the phone store had and wrote only the app-only messages"
# Restore only adds to the phone's store: every row that was there is still there, unchanged.
if [ -n "$(comm -23 /tmp/provider_before.txt /tmp/provider_first.txt)" ]; then
  echo "FAIL: a row of the phone's SMS store disappeared or changed during the restore" >&2
  comm -23 /tmp/provider_before.txt /tmp/provider_first.txt | sed 's/body=.*/body=<hidden>/' >&2
  exit 1
fi
restore_step app.jubudu.debug.RESTORE_HASH 'db-hash'
after=$(restore_log | grep 'db-hash' | tail -n 1 | sed 's/.*db-hash//')
echo "App database after restore:$after"
if [ "$before" != "$after" ]; then
  echo "FAIL: count and (date, address, body) hash differ after restore" >&2
  exit 1
fi
restore_step app.jubudu.debug.RESTORE_NOW 'restore-now done'
if ! restore_log | grep 'restore-now done' | tail -n 1 | grep -q 'added=0'; then
  echo "FAIL: a second restore added messages (not idempotent)" >&2
  restore_log >&2
  exit 1
fi
provider_snapshot /tmp/provider_second.txt
if ! cmp -s /tmp/provider_first.txt /tmp/provider_second.txt; then
  echo "FAIL: the second restore changed the phone's SMS store (rows were added)" >&2
  exit 1
fi
echo "OK: the phone's SMS store kept every row, and the second restore added none"
restore_step app.jubudu.debug.RESTORE_HASH 'db-hash'
again=$(restore_log | grep 'db-hash' | tail -n 1 | sed 's/.*db-hash//')
if [ "$before" != "$again" ]; then
  echo "FAIL: the second restore changed the database" >&2
  exit 1
fi
echo "OK: restore after wipe gives the same count and hash; a second restore adds nothing"

# 8. F20 delayed send, driven through the debug receiver (same dispatcher as the conversation and the
# notification reply): a 5-second delay; send then Cancel -> nothing reaches the phone's SMS store;
# send again then Send now -> exactly one sent row, and still exactly one after the original delay ran out.
cancel_marker=MARKCANCEL$RANDOM
now_marker=MARKNOW$RANDOM
send_delayed() { # <marker>
  local b64
  b64=$(printf 'delayed %s' "$1" | base64 | tr -d '\n')
  adb shell am broadcast -n "$package/app.jubudu.debug.SendDelayedReceiver" -a app.jubudu.debug.SEND_DELAYED \
    --es dest 5551230002 --es body_b64 "$b64" > /dev/null
}
step() { # <action>
  adb shell am broadcast -n "$package/app.jubudu.debug.SendDelayedReceiver" -a "$1" > /dev/null
}
wait_log() { # <pattern> <seconds>
  local deadline=$((SECONDS + $2))
  while [ "$SECONDS" -lt "$deadline" ]; do
    if adb logcat -d -s SendDelayed:I | tr -d '\r' | grep -E "$1" > /dev/null; then return 0; fi
    sleep 1
  done
  return 1
}

adb logcat -c
send_delayed "$cancel_marker"
wait_log 'send-delayed pending' 30 || { echo "FAIL: delayed send did not become pending" >&2; exit 1; }
step app.jubudu.debug.CANCEL_LAST
wait_log 'send-delayed cancelled' 30 || { echo "FAIL: cancel did not run" >&2; exit 1; }
sleep 8 # longer than the 5-second delay: a cancelled message must never go out
c_rows=$(provider_rows "$cancel_marker")
echo "Provider rows after cancel: $c_rows"
if [ "$c_rows" != 0 ]; then
  echo "FAIL: a cancelled delayed send reached the phone's SMS store" >&2
  exit 1
fi
echo "OK: cancelled delayed send sent nothing"

adb logcat -c
send_delayed "$now_marker"
wait_log 'send-delayed pending' 30 || { echo "FAIL: second delayed send did not become pending" >&2; exit 1; }
step app.jubudu.debug.NOW_LAST
wait_log 'send-delayed sent-now' 30 || { echo "FAIL: Send now did not run" >&2; exit 1; }
sleep 8 # past the original delay: the alarm must not send it a second time
n_rows=$(provider_rows "$now_marker")
echo "Provider rows after Send now: $n_rows"
if [ "$n_rows" != 1 ]; then
  echo "FAIL: expected exactly one sent row after Send now, got $n_rows" >&2
  exit 1
fi
echo "OK: Send now sent exactly one message"
