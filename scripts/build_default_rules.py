#!/usr/bin/env python3
"""Rebuild app/src/main/assets/default_rules.json from rules/**.

Requires Python 3.8+, standard library only.

Usage:
  python3 scripts/build_default_rules.py          # rewrite the asset
  python3 scripts/build_default_rules.py --check  # exit 1 if the asset is stale

Which files count: every *.json under rules/ holding a top-level "rules" list,
except the separate assets (brands/, tables/, sender_ids/, guards.json,
rule_guards.json). A folder without rule files (e.g. rules/iran/ before any
pack lands) contributes nothing.

Order: the asset's legacy order is frozen in scripts/default_rules_order.txt;
ids listed there come first in that order, all other rules follow sorted by
(-priority, file path, position in file). Ids listed but no longer present are
skipped. Format: json.dumps(indent=2, ensure_ascii=False), no trailing newline.
"""
import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RULES_DIR = ROOT / "rules"
ASSET = ROOT / "app/src/main/assets/default_rules.json"
ORDER = ROOT / "scripts/default_rules_order.txt"
ASSET_VERSION = "1.4"
EXCLUDED_DIRS = {"brands", "tables", "sender_ids"}
EXCLUDED_FILES = {"guards.json", "rule_guards.json"}


def rule_files():
    for path in sorted(RULES_DIR.rglob("*.json")):
        rel = path.relative_to(RULES_DIR)
        if rel.parts[0] in EXCLUDED_DIRS or (len(rel.parts) == 1 and rel.name in EXCLUDED_FILES):
            continue
        yield path


POLICY_FIELDS = ("sender_pattern", "body_pattern", "body_must_not_match", "sender_must_not_match")
# \d \w \b \s (and negations), \p{IsArabic}; the source is scanned token by token so `\\d` is not flagged.
POLICY_TOKEN = re.compile(r"\\(?:[dDwWbBsS]|[pP]\{IsArabic\})|\\.|\(\?<[=!]")


def policy_violations(pattern):
    """Regex policy findings (docs/regex-facts.md) for one pattern source."""
    found = []
    for tok in POLICY_TOKEN.finditer(pattern):
        text = tok.group(0)
        if text.startswith("(?<"):
            # Unbounded lookbehind: * + or {n,} inside the group.
            depth, i, in_class = 1, tok.end(), False
            while i < len(pattern) and depth:
                ch = pattern[i]
                if ch == "\\":
                    i += 2
                    continue
                if in_class:
                    in_class = ch != "]"
                elif ch == "[":
                    in_class = True
                elif ch == "(":
                    depth += 1
                elif ch == ")":
                    depth -= 1
                elif ch in "*+" or re.match(r"\{[0-9]+,\}", pattern[i:]):
                    found.append("unbounded lookbehind")
                    break
                i += 1
        elif len(text) > 2 or text[1] in "dDwWbBsS":
            found.append("uses " + text)
    return found


def check_policy(found):
    """Bundled rules under rules/iran/ must follow the regex policy: errors, not warnings."""
    errors = []
    for path, _, rule in found:
        if not path.startswith("rules/iran/"):
            continue
        match = rule.get("match", {})
        for field in POLICY_FIELDS:
            value = match.get(field)
            for pattern in [value] if isinstance(value, str) else (value or []):
                for problem in policy_violations(pattern):
                    errors.append(f"{path}: rule {rule['id']!r} {field}: {problem}")
    if errors:
        raise SystemExit("regex policy violations (docs/regex-facts.md):\n  " + "\n  ".join(errors))


def collect():
    found = []  # (sort key parts, rule)
    for path in rule_files():
        doc = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(doc, dict) or not isinstance(doc.get("rules"), list):
            raise SystemExit(f"{path}: no top-level 'rules' list")
        for index, rule in enumerate(doc["rules"]):
            found.append((path.relative_to(ROOT).as_posix(), index, rule))
    check_policy(found)
    ids = [r["id"] for _, _, r in found]
    dupes = sorted({i for i in ids if ids.count(i) > 1})
    if dupes:
        raise SystemExit(f"duplicate rule ids: {dupes}")
    return found


def build():
    found = collect()
    legacy = [
        line.strip()
        for line in ORDER.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.startswith("#")
    ]
    seen = set()
    for i in legacy:
        if i in seen:
            raise SystemExit(f"{ORDER.relative_to(ROOT)}: duplicate id {i!r}")
        seen.add(i)
    by_id = {r["id"]: r for _, _, r in found}
    stale = [i for i in legacy if i not in by_id]
    if stale:
        print(f"warning: ids in {ORDER.name} no longer in rules/: {stale}", file=sys.stderr)
    ordered = [by_id[i] for i in legacy if i in by_id]
    listed = set(legacy)
    rest = sorted((f for f in found if f[2]["id"] not in listed), key=lambda f: (-f[2]["priority"], f[0], f[1]))
    ordered += [r for _, _, r in rest]
    return json.dumps({"version": ASSET_VERSION, "rules": ordered}, indent=2, ensure_ascii=False)


def main():
    parser = argparse.ArgumentParser(description="Rebuild default_rules.json from rules/**.")
    parser.add_argument("--check", action="store_true", help="exit 1 if the asset is stale; write nothing")
    args = parser.parse_args()
    text = build()
    if args.check:
        if ASSET.read_text(encoding="utf-8") != text:
            print(f"{ASSET.relative_to(ROOT)} is stale: run python3 scripts/build_default_rules.py", file=sys.stderr)
            return 1
        print("default_rules.json is up to date")
        return 0
    ASSET.write_text(text, encoding="utf-8", newline="")
    print(f"wrote {ASSET.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
