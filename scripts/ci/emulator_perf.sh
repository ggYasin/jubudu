#!/usr/bin/env bash
# Speed measurement and baseline-profile capture on a booted emulator (F1). Called by .github/workflows/perf.yml.
#   Cold start time and inbox first-frame time (logcat "Fully drawn", fired when the first conversations are on screen)
#   with 10,000 and 50,000 invented messages in the database of the DEBUG or (BUILD=benchmark) release-code build (PerfSeedReceiver). Numbers go to the job
#   log and build/perf/numbers.txt. With PROFILE=true the 10,000 run also drives start, inbox, scroll and a conversation
#   and dumps the ART profile of the debug build as build/perf/baseline-prof.txt (copy it to app/src/main/baseline-prof.txt).
set -uo pipefail
cd "$(dirname "$0")/../.."
OUT=build/perf
mkdir -p "$OUT"
: > "$OUT/numbers.txt"
BUILD=${BUILD:-debug} # "benchmark" = the release code, debug-signed (the baseline profile must come from it)
if [ "$BUILD" = benchmark ]; then PKG=app.jubudu.bench; else PKG=app.jubudu.debug; fi
APK=$(ls app/build/outputs/apk/"$BUILD"/*.apk | head -n 1)
RUNS=${RUNS:-6}

say() { echo "$*" | tee -a "$OUT/numbers.txt"; }

adb install -r "$APK" > /dev/null || { echo "install failed"; exit 1; }
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0

prepare() { # prepare <count>: fresh data, role and permissions, seeded database
  adb shell pm clear "$PKG" > /dev/null
  for p in READ_SMS SEND_SMS RECEIVE_SMS READ_CONTACTS POST_NOTIFICATIONS READ_PHONE_STATE; do
    adb shell pm grant "$PKG" "android.permission.$p" > /dev/null 2>&1 || true
  done
  adb shell cmd role add-role-holder android.app.role.SMS "$PKG" > /dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard || true
  adb logcat -c
  adb shell am start -n "$PKG/app.jubudu.MainActivity" > /dev/null 2>&1 # creates the process and the database
  sleep 8
  adb shell am broadcast -n "$PKG/app.jubudu.debug.PerfSeedReceiver" -a app.jubudu.debug.PERF_SEED --ei count "$1" > /dev/null
  for _ in $(seq 1 120); do
    adb logcat -d | grep -q "perf seed done" && break
    sleep 2
  done
  adb shell am force-stop "$PKG"
  sleep 2
}

ms() { # "+1s234ms" / "+345ms" -> milliseconds
  awk -v t="$1" 'BEGIN { gsub(/\+/, "", t); s = 0; m = 0
    if (match(t, /[0-9]+s/)) s = substr(t, RSTART, RLENGTH - 1)
    if (match(t, /[0-9]+ms/)) m = substr(t, RSTART, RLENGTH - 2)
    print s * 1000 + m }'
}

measure() { # measure <count>
  local totals=() fulls=() i out t f
  for i in $(seq 0 "$RUNS"); do # run 0 is a warm-up and not counted
    adb shell am force-stop "$PKG"
    sleep 2
    adb logcat -c
    out=$(adb shell am start -W -n "$PKG/app.jubudu.MainActivity" | tr -d '\r')
    t=$(echo "$out" | awk '/TotalTime/ {print $2}')
    f=""
    for _ in $(seq 1 20); do
      f=$(adb logcat -d | grep "Fully drawn $PKG" | tail -n 1 | grep -o '+[0-9a-z]*ms')
      [ -n "$f" ] && break
      sleep 1
    done
    [ "$i" = 0 ] && continue
    [ -n "$t" ] && totals+=("$t")
    [ -n "$f" ] && fulls+=("$(ms "$f")")
  done
  say "PERF messages=$1 cold_start_total_ms=[${totals[*]}] inbox_first_frame_ms=[${fulls[*]}]"
  say "PERF messages=$1 cold_start_median_ms=$(printf '%s\n' "${totals[@]}" | sort -n | awk '{a[NR]=$1} END {print a[int((NR+1)/2)]}') inbox_first_frame_median_ms=$(printf '%s\n' "${fulls[@]}" | sort -n | awk '{a[NR]=$1} END {print a[int((NR+1)/2)]}')"
}

profile() {
  adb root > /dev/null 2>&1 || true
  sleep 3
  adb shell am force-stop "$PKG"
  sleep 2
  adb shell am start -W -n "$PKG/app.jubudu.MainActivity" > /dev/null
  sleep 6
  for _ in 1 2 3 4 5; do adb shell input swipe 540 1800 540 600 250; sleep 0.6; done
  for _ in 1 2 3; do adb shell input swipe 540 600 540 1800 250; sleep 0.6; done
  adb shell input tap 540 700 # the first conversation
  sleep 3
  for _ in 1 2 3; do adb shell input swipe 540 700 540 1700 250; sleep 0.6; done
  adb shell input keyevent KEYCODE_BACK
  sleep 2
  adb shell "kill -SIGUSR1 \$(pidof $PKG)" || true # makes ART write the profile now
  sleep 4
  # The profile in the text form baseline-prof.txt uses (HSPLpkg/Class;->method(sig)ret), through ART's profman.
  apk_path=$(adb shell pm path "$PKG" | head -n 1 | cut -d: -f2 | tr -d '\r')
  adb shell /apex/com.android.art/bin/profman --dump-classes-and-methods \
    --profile-file="/data/misc/profiles/cur/0/$PKG/primary.prof" --apk="$apk_path" --dex-location="$apk_path" \
    > "$OUT/baseline-prof.txt" 2> "$OUT/profman.err" || say "PROFILE: profman failed: $(head -c 300 "$OUT/profman.err")"
  sed -i 's/\r$//' "$OUT/baseline-prof.txt"
  head -n 3 "$OUT/baseline-prof.txt" | cut -c1-160 | tee -a "$OUT/numbers.txt"
  [ -f "$OUT/baseline-prof.txt" ] && say "PROFILE lines=$(wc -l < "$OUT/baseline-prof.txt")"
}

for n in ${PERF_SIZES:-10000 50000}; do
  prepare "$n"
  measure "$n"
  if [ "$n" = 10000 ] && [ "${PROFILE:-false}" = true ]; then profile; fi
done
exit 0
