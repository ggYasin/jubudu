#!/usr/bin/env python3
"""Replay testdata/persian/corpus.jsonl into an emulator via the debug broadcast.

Each row becomes:
  adb -s <serial> shell am broadcast -a app.jubudu.debug.INJECT_SMS \
      --es sender <sender> --es body_b64 <base64 of the UTF-8 body>
By default the commands are only printed; pass --run to execute them.
--no-provider-write sends BOTH extras write_provider=false and no_provider_write=true.
WARNING: on a real device, --allow-device is only as safe as the receiver: nothing
stops a provider write unless the receiver honours no_provider_write.
Only devices whose serial starts with `emulator-` are accepted. Anything else
needs --allow-device together with --no-provider-write.
"""
import argparse
import base64
import json
import shlex
import subprocess
import sys
from pathlib import Path

ACTION = "app.jubudu.debug.INJECT_SMS"
CORPUS = Path(__file__).resolve().parents[2] / "testdata" / "persian" / "corpus.jsonl"


def build_command(serial, row, no_provider_write):
    """adb joins its arguments and the device shell splits them again, so the
    remote command is sent as ONE quoted string (a sender such as "Bank Shahr"
    must survive)."""
    # Explicit component: since Android 8 an implicit broadcast does not reach a manifest receiver.
    remote = ["am", "broadcast", "-n", "app.jubudu.debug/app.jubudu.debug.InjectSmsReceiver", "-a", ACTION,
              "--es", "sender", row["sender"],
              "--es", "body_b64", base64.b64encode(row["body"].encode("utf-8")).decode("ascii")]
    if no_provider_write:
        remote += ["--ez", "write_provider", "false", "--ez", "no_provider_write", "true"]
    return ["adb", "-s", serial, "shell", " ".join(shlex.quote(x) for x in remote)]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--serial", required=True, help="adb serial, e.g. emulator-5554")
    ap.add_argument("--corpus", type=Path, default=CORPUS)
    ap.add_argument("--kind", action="append", help="only rows of this kind (repeatable)")
    ap.add_argument("--run", action="store_true", help="execute the adb commands (default: print only)")
    ap.add_argument("--allow-device", action="store_true", help="accept a non-emulator serial")
    ap.add_argument("--no-provider-write", action="store_true",
                    help="ask the receiver not to write to the SMS provider (required with --allow-device)")
    args = ap.parse_args()

    if not args.serial.startswith("emulator-"):
        if not (args.allow_device and args.no_provider_write):
            sys.exit(f"refusing device {args.serial!r}: serial must start with 'emulator-' "
                     "(or pass --allow-device together with --no-provider-write)")

    rows = [json.loads(line) for line in args.corpus.read_text(encoding="utf-8").splitlines() if line.strip()]
    for row in rows:
        if args.kind and row["kind"] not in args.kind:
            continue
        cmd = build_command(args.serial, row, args.no_provider_write)
        print(" ".join(shlex.quote(c) for c in cmd))
        if args.run:
            subprocess.run(cmd, check=True)


if __name__ == "__main__":
    main()
