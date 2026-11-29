#!/usr/bin/env bash
# Prints the adb command that injects one SMS into the DEBUG build's incoming
# pipeline (no real SMS needed). It does not run adb: copy the line, or pipe it:
#   scripts/dev/inject-sms.sh "Bank Shahr" "message text" | sh
# Usage: inject-sms.sh <sender> <body> [write_provider=false|true]
# Sender and body travel as base64 (sender_b64, body_b64), so spaces, quotes
# and any characters are safe on the command line.
set -euo pipefail

if [ $# -lt 2 ] || [ $# -gt 3 ]; then
  echo "usage: $0 <sender> <body> [true|false]" >&2
  exit 2
fi

sender_b64=$(printf '%s' "$1" | base64 | tr -d '\n')
body_b64=$(printf '%s' "$2" | base64 | tr -d '\n')
write_provider=${3:-false}

printf "adb shell am broadcast -n app.jubudu.debug/app.jubudu.debug.InjectSmsReceiver -a app.jubudu.debug.INJECT_SMS --es sender_b64 '%s' --es body_b64 '%s' --ez write_provider %s\n" \
  "$sender_b64" "$body_b64" "$write_provider"
