"""Regex policy check (docs/regex-facts.md) on a pattern's SOURCE text.

Same algorithm as app/src/main/kotlin/app/jubudu/data/rules/RegexPolicy.kt; both are tested against
scripts/regex_policy_cases.json (python3 scripts/test_regex_policy.py, and RegexPolicyTest in the app).
Codes: shorthand, is_arabic, unicode_flag, unbounded_lookbehind.
"""
import re

ORDER = ("shorthand", "is_arabic", "unicode_flag", "unbounded_lookbehind")
MESSAGES = {
    "shorthand": "uses \\d \\w \\s or \\b (Unicode-aware on Android, ASCII on the JVM); use an explicit class",
    "is_arabic": "uses \\p{IsArabic} or a variant (fails on Android 8); use \\p{InArabic} or a range",
    "unicode_flag": "uses the (?U) flag (fails on Android); use explicit classes",
    "unbounded_lookbehind": "has an unbounded lookbehind (fails on Android); bound it, e.g. {0,5}",
}
INLINE_FLAGS = re.compile(r"\(\?([a-zA-Z]*)(?:-[a-zA-Z]*)?[:)]")
OPEN_RANGE = re.compile(r"\{[0-9]+,\}")


def _skip_quote(pattern, i):
    end = pattern.find("\\E", i + 2)
    return len(pattern) if end < 0 else end + 2


def _class_start(pattern, i):
    """Index of the first class member after the '[' at i (a leading ] is a literal member)."""
    j = i + 1
    if pattern[j : j + 1] == "^":
        j += 1
    if pattern[j : j + 1] == "]":
        j += 1
    return j


def _unbounded_lookbehind(pattern, start):
    depth, class_depth, i = 1, 0, start
    while i < len(pattern) and depth > 0:
        c = pattern[i]
        if c == "\\":
            i = _skip_quote(pattern, i) if pattern.startswith("\\Q", i) else i + 2
            continue
        if class_depth > 0:
            if c == "[":
                class_depth += 1
            elif c == "]":
                class_depth -= 1
        elif c == "[":
            class_depth = 1
            i = _class_start(pattern, i)
            continue
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
        elif c == "*":
            return True
        elif c == "+":
            if pattern[i - 1 : i] not in ("?", "}"):
                return True
        elif c == "{":
            m = OPEN_RANGE.match(pattern, i)
            if m:
                return True
        i += 1
    return False


def _is_arabic_name(name):
    # The "Is" prefix is case-sensitive on the JVM, the script name is not.
    return name.startswith("Is") and name[2:].lower() in ("arabic", "arab")


def codes(pattern):
    found = set()
    class_depth, i = 0, 0
    while i < len(pattern):
        c = pattern[i]
        if c == "\\" and i + 1 < len(pattern):
            nxt = pattern[i + 1]
            if nxt == "Q":
                i = _skip_quote(pattern, i)
                continue
            if nxt in "dDwWsSbB":
                found.add("shorthand")
            elif nxt in "pP" and pattern[i + 2 : i + 3] == "{":
                close = pattern.find("}", i + 3)
                if close > 0 and _is_arabic_name(pattern[i + 3 : close]):
                    found.add("is_arabic")
            i += 2
            continue
        if class_depth > 0:
            if c == "[":
                class_depth += 1
            elif c == "]":
                class_depth -= 1
            i += 1
            continue
        if c == "[":
            class_depth = 1
            i = _class_start(pattern, i)
            continue
        if pattern.startswith("(?<=", i) or pattern.startswith("(?<!", i):
            if _unbounded_lookbehind(pattern, i + 4):
                found.add("unbounded_lookbehind")
        elif c == "(" and pattern[i + 1 : i + 2] == "?":
            m = INLINE_FLAGS.match(pattern, i)
            if m and "U" in m.group(1):
                found.add("unicode_flag")
        i += 1
    return [k for k in ORDER if k in found]


def violations(pattern):
    return [MESSAGES[k] for k in codes(pattern)]
