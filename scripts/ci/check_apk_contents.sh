#!/usr/bin/env bash
# Checks what is packaged in an APK and prints its size.
# Usage: scripts/ci/check_apk_contents.sh <apk>
# Exit status: 0 ok, 1 a forbidden file is packaged, 2 usage or unreadable APK.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <apk>" >&2
  exit 2
fi
apk=$1
if [ ! -f "$apk" ]; then
  echo "error: no such file: $apk" >&2
  exit 2
fi

bytes=$(wc -c < "$apk" | tr -d ' ')
mib=$(awk -v b="$bytes" 'BEGIN { printf "%.2f", b / 1048576 }')
echo "APK size: $bytes bytes ($mib MiB) - $apk"

# Listed into a variable first: an unreadable archive must fail, and
# `unzip | grep -q` can report a broken pipe under pipefail.
if ! entries=$(unzip -Z1 "$apk"); then
  echo "error: cannot read the APK as a zip archive: $apk" >&2
  exit 2
fi

status=0
for forbidden in assets/sender_ids.db; do
  if grep -qxF -- "$forbidden" <<< "$entries"; then
    echo "FAIL: the APK contains $forbidden" >&2
    status=1
  fi
done

if [ "$status" -eq 0 ]; then
  echo "OK: no forbidden files in the APK"
fi
exit "$status"
