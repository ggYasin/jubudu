#!/usr/bin/env bash
# Prints the adb command that injects one SMS into the DEBUG build's incoming
# pipeline (no real SMS needed). It does not run adb: copy the line, or pipe it:
#   scripts/dev/inject-sms.sh SENDER "message text" | sh
# Usage: inject-sms.sh <sender> <body> [write_provider=false|true]
# The body travels as base64, so any characters are safe on the command line.
set -euo pipefail

if [ $# -lt 2 ] || [ $# -gt 3 ]; then
  echo "usage: $0 <sender> <body> [true|false]" >&2
  exit 2
fi

sender=$1
body=$2
write_provider=${3:-false}
b64=$(printf '%s' "$body" | base64 | tr -d '\n')

printf "adb shell am broadcast -n app.jubudu.debug/app.jubudu.debug.InjectSmsReceiver -a app.jubudu.debug.INJECT_SMS --es sender '%s' --es body_b64 '%s' --ez write_provider %s\n" \
  "${sender//\'/}" "$b64" "$write_provider"
