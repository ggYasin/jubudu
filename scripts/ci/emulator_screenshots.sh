#!/usr/bin/env bash
# Screenshot tour of the DEBUG build on a booted emulator (API 34), with the invented
# Persian corpus loaded. Called by .github/workflows/emulator.yml when `screenshots` is true.
# Technique: adb only. `uiautomator dump` finds elements by text / content description,
# `input tap` drives them, `screencap` saves the real screen. Persian typing (impossible
# with `input text`) goes through the SearchShotTest helper (androidTest, runs only with -e shots true).
# A screen that cannot be reached is skipped with a line in tour.log; the tour never fails
# as a whole. Hard cap: 10 minutes. Output: build/screenshots/*.png and tour.log.
set -uo pipefail

cd "$(dirname "$0")/../.."
OUT=build/screenshots
mkdir -p "$OUT"
LOG=$OUT/tour.log
: > "$LOG"
START=$SECONDS
CAP=600
PKG=app.jubudu.debug
DUMP=$OUT/.ui.xml
TAP="python3 scripts/ci/ui_tap.py"

log() { echo "[$((SECONDS - START))s] $*" | tee -a "$LOG"; }
over() { [ $((SECONDS - START)) -ge $CAP ]; }

dump() { # writes the current UI tree to $DUMP
  adb shell uiautomator dump /sdcard/w.xml > /dev/null 2>&1 && adb exec-out cat /sdcard/w.xml > "$DUMP" 2> /dev/null
}

# find <regex> [tap options]: waits up to 12 s; prints "x y"
find_xy() {
  local rx=$1; shift
  local end=$((SECONDS + 12))
  while [ "$SECONDS" -lt "$end" ] && ! over; do
    dump && $TAP "$DUMP" "$rx" "$@" 2> /dev/null && return 0
    sleep 1
  done
  return 1
}

tap() { # tap <regex> [options]
  local xy
  xy=$(find_xy "$@") || { log "NOT FOUND: $1"; return 1; }
  adb shell input tap $xy
  sleep 1.5
}

scroll_tap() { # scroll_tap <regex> [options]: like tap, scrolling the list up to 4 times
  local n xy
  for n in 1 2 3; do adb shell input swipe 540 700 540 1700 200; done # back to the top of the list
  for n in 0 1 2 3 4; do
    dump && xy=$($TAP "$DUMP" "$@" 2> /dev/null) && { adb shell input tap $xy; sleep 1.5; return 0; }
    adb shell input swipe 540 1700 540 700 300; sleep 1
  done
  log "NOT FOUND (scrolled): $1"; return 1
}

tap_try() { # one dump, no waiting; used for optional taps
  dump && local xy && xy=$($TAP "$DUMP" "$@" 2> /dev/null) && adb shell input tap $xy && sleep 1.5
}

shot() { # shot <name>
  sleep 1
  if adb exec-out screencap -p > "$OUT/$1.png" && [ -s "$OUT/$1.png" ]; then
    log "shot $1"
  else
    rm -f "$OUT/$1.png"; log "SHOT FAILED: $1"
  fi
}

back() { adb shell input keyevent KEYCODE_BACK; sleep 1.2; }

in_inbox() { dump && grep -q 'content-desc="Settings"' "$DUMP" && grep -q 'content-desc="Search"' "$DUMP"; }

log "tour starts"
adb shell settings put global window_animation_scale 0 || true
adb shell settings put global transition_animation_scale 0 || true
adb shell settings put global animator_duration_scale 0 || true
adb shell cmd uimode night no || true

APK=app/build/outputs/apk/debug/Jubudu-debug.apk
TESTAPK=$(ls app/build/outputs/apk/androidTest/debug/*.apk 2> /dev/null | head -n 1)
adb install -r "$APK" > /dev/null || { log "install failed"; exit 0; }
[ -n "$TESTAPK" ] && adb install -r "$TESTAPK" > /dev/null

for p in READ_SMS SEND_SMS RECEIVE_SMS READ_CONTACTS POST_NOTIFICATIONS READ_PHONE_STATE; do
  adb shell pm grant "$PKG" "android.permission.$p" > /dev/null 2>&1 || true
done
adb shell cmd role add-role-holder android.app.role.SMS "$PKG" > /dev/null 2>&1 || log "role not set"

adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell am start -n "$PKG/app.jubudu.MainActivity" > /dev/null 2>&1 ||
  adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 5

# Onboarding: advance until the inbox shows (at most 14 screens).
for _ in $(seq 1 14); do
  over && break
  if in_inbox; then break; fi
  [ "$_" = 1 ] && shot 00-onboarding-welcome
  tap_try '^Get started$' || tap_try '^Done$' || tap_try '^Skip for now$' ||
    tap_try '^(Grant permissions|Set as default)$' || tap_try '^(Allow|While using the app)$' || sleep 2
done
if in_inbox; then log "inbox reached"; else log "inbox NOT reached"; shot 00-stuck; fi

# Load the invented corpus (debug inject receiver, no write to the SMS store).
python3 scripts/dev/seed_persian.py --serial "$(adb get-serialno)" --run --no-provider-write > "$OUT/seed.out" 2>&1 ||
  log "seeding reported errors (see seed.out)"
log "seeded $(grep -c 'am broadcast' "$OUT/seed.out") commands"
sleep 20 # the pipeline categorizes in the background

shot 01-inbox-all

# One shot per category chip that exists.
for c in Important Promotional Personal Unknown OTP Spam Transactions Bills Offers; do
  over && break
  if tap_try "^$c\$" --index 0; then
    lc=$(echo "$c" | tr 'A-Z' 'a-z')
    shot "02-inbox-$lc"
  fi
done
tap_try '^All$' || true

# 05: long-press on a category chip.
if dump && xy=$($TAP "$DUMP" '^(Personal|OTP|Spam|Promotional|Important)$' 2> /dev/null); then
  adb shell input swipe $xy $xy 900
  sleep 1.5
  shot 05-category-menu
  back
else
  log "SKIP 05-category-menu: no chip"
fi
in_inbox || back
tap_try '^All$' || true

# 03: a conversation with Persian text (a row whose text has Persian letters).
if tap '[\u0600-\u06FF]' --index 0; then
  shot 03-conversation-persian
  back
else
  log "SKIP 03-conversation-persian"
fi
in_inbox || back

# 04: a message with a verification code (Persian row mentioning a code), found by scrolling the inbox.
tap_try '^All$' || true
if scroll_tap '(رمز|کد)'; then
  shot 04-conversation-code
  back
else
  log "SKIP 04-conversation-code"
fi
in_inbox || back
# 02-spam: chips beyond the right edge
adb shell input swipe 900 510 100 510 300
if tap_try '^(Spam|OTP)$'; then shot 02-inbox-spam-or-otp; fi
tap_try '^All$' || true

# 06: search with a Persian query, through the helper test (which relaunches the app).
if [ -n "$TESTAPK" ]; then
  q=$(printf 'بانک' | base64)
  adb shell am instrument -w -e shots true -e query_b64 "$q" -e out /data/local/tmp/06-search-persian.png \
    -e class app.jubudu.SearchShotTest "$PKG.test/androidx.test.runner.AndroidJUnitRunner" >> "$LOG" 2>&1
  if adb pull /data/local/tmp/06-search-persian.png "$OUT/06-search-persian.png" > /dev/null 2>&1; then
    log "shot 06-search-persian"
  else
    log "SKIP 06-search-persian: helper produced nothing"
  fi
  adb shell am force-stop "$PKG"
  adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
  sleep 4
else
  log "SKIP 06-search-persian: no test apk"
fi
in_inbox || back

# Settings.
if tap '^Settings$' --last; then
  shot 07-settings-root
  if scroll_tap '^Inbox$'; then
    shot 08-settings-inbox
    back
  else log "SKIP 08-settings-inbox"; fi
  if scroll_tap '^Backup' ; then shot 09-settings-backup; back; else log "SKIP 09-settings-backup"; fi
  if scroll_tap '^Appearance$'; then shot 14-settings-appearance; back; else log "SKIP 14-settings-appearance"; fi
  if scroll_tap '^Manage rules$'; then
    sleep 2
    shot 10-rules
    if tap '.' --after 'Bundled rules'; then shot 11-rule-detail; back; else log "SKIP 11-rule-detail"; fi
    back
  else log "SKIP 10-rules"; fi
  if scroll_tap '^About$'; then
    shot 12-about
    back
  else log "SKIP 12-about"; fi
  back
else
  log "SKIP settings: no button"
fi
in_inbox || back

# Dark theme through the system switch (theme setting is System default).
adb shell cmd uimode night yes || true
sleep 3
if in_inbox; then shot 13-inbox-dark; else log "SKIP 13: not on inbox"; fi
for c in Finance Alerts; do
  if tap_try "^$c\$" --last; then shot "15-$(echo "$c" | tr 'A-Z' 'a-z')-dark"; fi
done
adb shell cmd uimode night no || true

log "tour done"
rm -f "$DUMP"
exit 0
