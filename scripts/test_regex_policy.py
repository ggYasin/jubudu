#!/usr/bin/env python3
"""Checks scripts/regex_policy.py against the shared table (same table as RegexPolicyTest.kt)."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import regex_policy  # noqa: E402

cases = json.loads((Path(__file__).resolve().parent / "regex_policy_cases.json").read_text(encoding="utf-8"))["cases"]
bad = [(c["pattern"], c["codes"], regex_policy.codes(c["pattern"])) for c in cases if regex_policy.codes(c["pattern"]) != c["codes"]]
for pattern, want, got in bad:
    print(f"FAIL {pattern!r}: expected {want}, got {got}")
print(f"{len(cases) - len(bad)}/{len(cases)} cases pass")
sys.exit(1 if bad else 0)
