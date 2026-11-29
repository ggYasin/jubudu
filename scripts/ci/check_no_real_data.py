#!/usr/bin/env python3
"""Fail if a tracked file contains something that looks like real personal data.

Checked patterns (nothing else):
  * Iranian mobile numbers: 09 / 989 / +989 / 00989 followed by 9 digits,
    with optional spaces or dashes inside; Persian digits are normalised
  * 16-digit card numbers that pass the Luhn check
  * IR + 24 digit IBANs that pass the mod-97 check

Allowed: mobile numbers in the fake range (the 9 digits after the prefix start
with five zeros, e.g. +989000000001), and the values listed in
testdata/allowed-numbers.txt (one per line: "<value> <reason>").
The same rules are mirrored by PersianCorpusTest.

Usage: python3 -I scripts/ci/check_no_real_data.py
"""
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ALLOW_FILE = ROOT / "testdata" / "allowed-numbers.txt"

MOBILE = re.compile(r"(?<![0-9])(?:\+98|0098|98|0)[\s-]?9(?:[\s-]?[0-9]){9}(?![0-9])")
CARD = re.compile(r"(?<![0-9])[0-9]{4}(?:[\s-]?[0-9]{4}){3}(?![0-9])")
IBAN = re.compile(r"(?i)(?<![0-9A-Za-z])IR(?:\s?[0-9]){24}(?![0-9])")
FAKE_MOBILE_TAIL = re.compile(r"^00000[0-9]{4}$")
DIGITS = str.maketrans("۰۱۲۳۴۵۶۷۸۹٠١٢٣٤٥٦٧٨٩", "01234567890123456789")


def squash(value: str) -> str:
    """Drop separators and upper-case, for the range, checksum and allow-list tests."""
    return re.sub(r"[\s-]", "", value).upper()


def luhn_ok(digits: str) -> bool:
    total = 0
    for i, ch in enumerate(reversed(digits)):
        d = int(ch)
        if i % 2 == 1:
            d *= 2
            if d > 9:
                d -= 9
        total += d
    return total % 10 == 0


def iban_ok(iban: str) -> bool:
    moved = iban[4:] + iban[:4]
    num = "".join(str(int(c, 36)) for c in moved)
    return int(num) % 97 == 1


def load_allowed() -> set:
    allowed = set()
    if ALLOW_FILE.exists():
        for line in ALLOW_FILE.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            value, _, reason = line.partition(" ")
            if not reason.strip():
                print(f"{ALLOW_FILE}: allow entry without a reason: {value[:4]}...{value[-2:]}")
                sys.exit(1)
            allowed.add(value)
    return allowed


def findings(text: str, allowed: set):
    text = text.translate(DIGITS)
    for m in MOBILE.finditer(text):
        v = squash(m.group(0))
        if FAKE_MOBILE_TAIL.match(v[-9:]) or v in allowed:
            continue
        yield "mobile number", v
    for m in CARD.finditer(text):
        v = squash(m.group(0))
        if luhn_ok(v) and v not in allowed:
            yield "card number (Luhn ok)", v
    for m in IBAN.finditer(text):
        v = squash(m.group(0))
        if iban_ok(v) and v not in allowed:
            yield "IBAN (mod-97 ok)", v


def main() -> int:
    allowed = load_allowed()
    files = subprocess.run(
        ["git", "-C", str(ROOT), "ls-files", "-z"], capture_output=True, check=True
    ).stdout.split(b"\0")
    bad = 0
    for raw in files:
        if not raw:
            continue
        path = ROOT / raw.decode("utf-8")
        if not path.is_file() or path == ALLOW_FILE:
            continue
        data = path.read_bytes()
        if b"\0" in data[:8192]:
            continue  # binary
        text = data.decode("utf-8", errors="replace")
        for what, value in findings(text, allowed):
            bad += 1
            # Print a masked value: the log itself must not leak the number.
            print(f"{path.relative_to(ROOT)}: {what}: {value[:4]}...{value[-2:]}")
    if bad:
        print(f"{bad} possible real value(s). Replace with fakes (+989000000001 upward) "
              "or list a justified exception in testdata/allowed-numbers.txt.")
        return 1
    print("check_no_real_data: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
