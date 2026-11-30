#!/usr/bin/env python3
"""Rebuild app/src/main/assets/rules/iran/pack.json from rules/iran/pack/.

Requires Python 3.8+, standard library only.

Usage:
  python3 scripts/build_iran_rules.py          # check the pack, rewrite the asset
  python3 scripts/build_iran_rules.py --check  # exit 1 if a check fails or the asset is stale

Specification: rules-port-spec sections 1.2 to 1.4 (line format, normalisation, checks) and
rules/iran/README.md. The phrase compiler below is the REFERENCE compiler: the Kotlin
PhraseCompiler (app/jubudu/domain/iranrules) must produce exactly the same regex strings.

Asset: json.dumps(indent=1, ensure_ascii=False) plus one trailing newline; families sorted by file
path; keys in a fixed order. The fingerprint is the sha256 (hex) of the bytes of every data file of
the pack (everything under rules/iran/pack/ except codes/rules.md, which is documentation), in the
order of their paths relative to the pack folder, concatenated without separator.
"""
import argparse
import hashlib
import json
import re
import sys
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PACK_DIR = ROOT / "rules/iran/pack"
ASSET = ROOT / "app/src/main/assets/rules/iran/pack.json"
DOC_FILES = {"codes/rules.md"}

# ---------------------------------------------------------------- file kinds and header keys

PHRASE_KINDS = {
    "block", "protect", "keywords", "keywords-after", "context", "skip", "cleanup", "qualifier",
    "reject-after", "reject-before", "veto",
}
SPECIAL_KINDS = {"brands", "link-hosts-generic", "relationship", "settings"}
SENDER_TYPES = {"alpha", "mobile", "bulk", "landline", "short"}
BRAND_TYPES = {"bank", "fintech", "operator", "shop", "app", "platform"}
REQUIRES = {"link", "nolink", "optout", "amount", "contact"}
STRENGTHS = {"strong", "medium", "weak"}
ROLES = {"cue", "marker", "act", "not-evidence"}

# kind -> allowed header keys (kind and purpose always allowed)
HEADER_KEYS = {
    "block": {"outcome", "strength", "structural", "setting", "default", "escalate", "senders", "not_senders", "requires"},
    "protect": {"level", "requires_code", "match", "senders", "not_senders", "requires"},
    "keywords": {"weak", "letters_only"},
    "keywords-after": set(),
    "context": set(),
    "skip": {"max_unknown_words", "max_unknown_words_before_colon", "max_unknown_words_with_context", "window"},
    "cleanup": set(),
    "qualifier": {"outcome"},
    "reject-after": set(),
    "reject-before": set(),
    "veto": {"reach"},
    "brands": set(),
    "link-hosts-generic": set(),
    "relationship": {"from", "evidence"},
    "settings": {"state_broadcast", "footer_number_senders", "political_rally_outcome", "charity_appeal_outcome"},
}
SECTION_KEYS = {"strength", "role", "needs", "reach", "words", "head", "single", "with"}
SETTING_NAMES = {"state_broadcast", "footer_number_senders", "political_rally_outcome", "charity_appeal_outcome"}
PROTECT_CLASSES = {"code", "contact", "missedcall", "bank", "order", "service", "public-safety"}

# ---------------------------------------------------------------- rule text (spec 2.1) in Python


def _norm_char(c):
    """PersianText.map: returns the replacement string ('' = removed)."""
    code = ord(c)
    if code < 0xA0:
        return c
    if code in (0x00A0, 0x202F, 0x200C):
        return " "
    if code in (0x00AD, 0x061C, 0x0640, 0x0670, 0x200B, 0x200D, 0x200E, 0x200F, 0x2060, 0xFEFF):
        return ""
    if code in (0x0649, 0x064A):
        return "\u06cc"
    if code == 0x0643:
        return "\u06a9"
    if code == 0x06C0:
        return "\u0647"
    if code == 0x066B:
        return "."
    if code == 0x066C:
        return ","
    if 0x0660 <= code <= 0x0669:
        return chr(0x30 + code - 0x0660)
    if 0x06F0 <= code <= 0x06F9:
        return chr(0x30 + code - 0x06F0)
    if 0x064B <= code <= 0x065F or 0x06D6 <= code <= 0x06ED or 0x202A <= code <= 0x202E or 0x2066 <= code <= 0x2069:
        return ""
    if unicodedata.category(c) == "Zs":
        return " "
    return c


RULE_FOLD = {0x0623: "\u0627", 0x0625: "\u0627", 0x0671: "\u0627", 0x0629: "\u0647", 0x066A: "%",
             0x000D: "\n", 0x2028: "\n", 0x2029: "\n"}


def rule_text(s):
    s = s[:1000]
    s = "".join(_norm_char(c) for c in s)
    return "".join(RULE_FOLD.get(ord(c), c) for c in s)


# ---------------------------------------------------------------- phrase compiler (spec 1.2)

LETTER_CLASS = "A-Za-z\u0620-\u064a\u0671-\u06d3\u06fa-\u06ff"
WS = "[ \\t\\n]"
REGEX_SPECIAL = set("\\^$.|?*+()[]{}-")


def is_letter(c):
    code = ord(c)
    return ("a" <= c <= "z") or ("A" <= c <= "Z") or 0x0620 <= code <= 0x064A or 0x0671 <= code <= 0x06D3 \
        or 0x06FA <= code <= 0x06FF


def _escape(c):
    if "a" <= c <= "z" or "A" <= c <= "Z":
        return "[%s%s]" % (c.lower(), c.upper())
    return "\\" + c if c in REGEX_SPECIAL else c


def tokenize(phrase):
    """Return (tokens, no_left_boundary, no_right_boundary). Token = (kind, text)."""
    p = phrase
    star_left = p.startswith("*")
    if star_left:
        p = p[1:]
    star_right = p.endswith("*")
    if star_right:
        p = p[:-1]
    toks = []
    i = 0
    n = len(p)
    while i < n:
        c = p[i]
        if c == "^" and i == 0:
            toks.append(("bol", c))
        elif c == "$" and i == n - 1:
            toks.append(("eol", c))
        elif c == " ":
            while i + 1 < n and p[i + 1] == " ":
                i += 1
            toks.append(("sp", " "))
        elif c == "~":
            toks.append(("opt", c))
        elif p.startswith("{n}", i):
            toks.append(("num", "{n}"))
            i += 2
        elif p.startswith("{gap}", i):
            toks.append(("gap", "{gap}"))
            i += 4
        else:
            toks.append(("lit", c))
        i += 1
    return toks, star_left, star_right, p


def compile_phrase(phrase):
    """Compile one phrase to (regex, literal)."""
    toks, star_left, star_right, body = tokenize(phrase)
    # boundaries look at the first and last character of the phrase once the stars are removed
    out = []
    if body and is_letter(body[0]) and not star_left:
        out.append("(?<![%s])" % LETTER_CLASS)
    for kind, text in toks:
        if kind == "bol":
            out.append("^" + WS + "*")
        elif kind == "eol":
            out.append(WS + "*$")
        elif kind == "sp":
            out.append(WS + "+")
        elif kind == "opt":
            out.append(WS + "*")
        elif kind == "num":
            out.append("(?<![0-9])[0-9]+")
        elif kind == "gap":
            out.append("[^\\n]{0,25}?")
        else:
            out.append(_escape(text))
    if body and is_letter(body[-1]) and not star_right:
        out.append("(?![%s])" % LETTER_CLASS)
    # literal: the longest run of literal characters
    best = ""
    cur = ""
    for kind, text in toks:
        if kind == "lit":
            cur += text
        else:
            if len(cur) > len(best):
                best = cur
            cur = ""
    if len(cur) > len(best):
        best = cur
    return "".join(out), best


def phrase_words(text):
    """Word segments of a phrase (stars, anchors removed; tokens {n} {gap} are not words)."""
    t = text.strip("*^$")
    t = t.replace("{n}", " ").replace("{gap}", " ").replace("~", " ")
    return [w for w in t.split(" ") if w]


# ---------------------------------------------------------------- reading files


class Report:
    def __init__(self):
        self.errors = []
        self.warnings = []

    def error(self, where, msg):
        self.errors.append("ERROR %s: %s" % (where, msg))

    def warn(self, where, msg):
        self.warnings.append("WARN  %s: %s" % (where, msg))


HEADER_TOKEN = re.compile(r'\s*([A-Za-z_][A-Za-z0-9_-]*)=("[^"]*"|[^\s"]+)')


def parse_keys(text, where, rep):
    """Parse ' key=value key="value with spaces"' pairs; returns an ordered list of (key, value)."""
    pairs = []
    pos = 0
    text = text.rstrip()
    while pos < len(text):
        m = HEADER_TOKEN.match(text, pos)
        if not m:
            rep.error(where, "malformed key=value list near %r" % text[pos:pos + 30])
            return pairs
        v = m.group(2)
        if v.startswith('"'):
            v = v[1:-1]
        pairs.append((m.group(1), v))
        pos = m.end()
    return pairs


def kind_of_filename(rel):
    stem = rel.split("/")[-1][:-4]
    for prefix in ("block", "protect", "qualifier", "veto"):
        if stem.startswith(prefix + "-"):
            return prefix
    return stem


class Section:
    def __init__(self, keys, purpose):
        self.keys = keys  # dict without purpose
        self.purpose = purpose
        self.phrases = []  # (line number, text)


class SourceFile:
    def __init__(self, rel):
        self.rel = rel
        self.kind = None
        self.header = {}
        self.purpose = ""
        self.sections = []  # first section holds phrases before any section line
        self.lines = []  # for brands / link hosts: (line number, text)


def read_pack_file(rel, rep):
    path = PACK_DIR / rel
    raw = path.read_bytes()
    where = rel
    if raw.startswith(b"\xef\xbb\xbf"):
        rep.error(where, "BOM")
    if b"\r" in raw:
        rep.error(where, "CR in file (LF line endings only)")
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as e:
        rep.error(where, "not UTF-8: %s" % e)
        return None
    sf = SourceFile(rel)
    lines = text.split("\n")
    if lines and lines[-1] == "":
        lines.pop()
    if not lines or not lines[0].startswith("#!") or lines[0].startswith("#! section"):
        rep.error(where + ":1", "line 1 must be the #! header")
        return None
    pairs = parse_keys(lines[0][2:], where + ":1", rep)
    if not pairs or pairs[0][0] != "kind":
        rep.error(where + ":1", "header must start with kind=")
        return None
    seen = set()
    for k, v in pairs:
        if k in seen:
            rep.error(where + ":1", "duplicate header key %s" % k)
        seen.add(k)
        if k == "purpose":
            sf.purpose = v
        elif k != "kind":
            sf.header[k] = v
    sf.kind = pairs[0][1]
    if sf.kind not in PHRASE_KINDS and sf.kind not in SPECIAL_KINDS:
        rep.error(where + ":1", "unknown kind %r" % sf.kind)
        return None
    expected = kind_of_filename(rel)
    if expected != sf.kind:
        rep.error(where + ":1", "kind=%s does not match the file name (expected %s)" % (sf.kind, expected))
    allowed = HEADER_KEYS[sf.kind]
    for k in sf.header:
        if k not in allowed:
            rep.error(where + ":1", "unknown header key %r for kind %s" % (k, sf.kind))
    current = Section({}, "")
    sf.sections.append(current)
    for no, line in enumerate(lines[1:], start=2):
        w = "%s:%d" % (rel, no)
        if "\t" in line:
            rep.error(w, "tab character")
        if line != line.rstrip(" "):
            rep.error(w, "trailing space")
        if line.startswith("#! section"):
            if sf.kind not in PHRASE_KINDS and sf.kind != "relationship":
                rep.error(w, "section lines are not allowed in kind %s" % sf.kind)
            sp = parse_keys(line[len("#! section"):], w, rep)
            keys = {}
            purpose = ""
            for k, v in sp:
                if k in keys:
                    rep.error(w, "duplicate section key %s" % k)
                if k == "purpose":
                    purpose = v
                elif k not in SECTION_KEYS:
                    rep.error(w, "unknown section key %r" % k)
                else:
                    keys[k] = v
            current = Section(keys, purpose)
            sf.sections.append(current)
            continue
        if line.startswith("#!"):
            rep.error(w, "unknown #! line (only the header and '#! section' exist)")
            continue
        if line.startswith("#"):
            if re.search(r"[0-9]{4,}", normalise_digits(line)):
                rep.error(w, "comment line contains a digit run of 4 or more")
            continue
        if line.strip() == "":
            continue
        if sf.kind == "settings":
            rep.error(w, "settings.txt holds header keys only")
            continue
        text = line
        note = None
        idx = text.find(" # ")
        if idx >= 0:
            note = text[idx + 3:]
            text = text[:idx]
        if note is not None and re.search(r"[0-9]{4,}", normalise_digits(note)):
            rep.error(w, "note contains a digit run of 4 or more")
        if sf.kind in ("brands", "link-hosts-generic"):
            if text.strip(" "):
                sf.lines.append((no, text.rstrip(" ")))
            continue
        text = text.strip(" ")
        if text:
            current.phrases.append((no, text))
    # check 11 on purposes
    for pur, label in [(sf.purpose, rel + ":1")] + [(s.purpose, rel + ": section") for s in sf.sections]:
        if re.search(r"[0-9]{4,}", normalise_digits(pur)):
            rep.error(label, "purpose contains a digit run of 4 or more")
    return sf


def normalise_digits(s):
    return "".join(_norm_char(c) if (0x0660 <= ord(c) <= 0x0669 or 0x06F0 <= ord(c) <= 0x06F9) else c for c in s)


# ---------------------------------------------------------------- checks on one phrase

FORBIDDEN_RAW = [r"\\[dwbsDWBS]", r"\(\?[a-zA-Z-]*[a-zA-Z]", r"\\p\{IsArabic\}"]


def check_regex_policy(where, regex, rep):
    for pat in FORBIDDEN_RAW:
        if re.search(pat, regex):
            rep.error(where, "pattern uses a forbidden construct (%s): %s" % (pat, regex[:60]))
    # lookbehind with unbounded quantifier
    for m in re.finditer(r"\(\?<[!=]", regex):
        depth = 1
        i = m.end()
        start = i
        while i < len(regex) and depth:
            c = regex[i]
            if c == "\\":
                i += 2
                continue
            if c == "(":
                depth += 1
            elif c == ")":
                depth -= 1
            i += 1
        inner = regex[start:i - 1]
        inner_clean = re.sub(r"\\.", "", inner)
        inner_clean = re.sub(r"\[[^\]]*\]", "", inner_clean)
        if re.search(r"[*+]|\{[0-9]+,\}", inner_clean):
            rep.error(where, "unbounded lookbehind: %s" % regex[:60])
    try:
        re.compile(regex)
    except re.error as e:
        rep.error(where, "pattern does not compile in Python: %s (%s)" % (e, regex[:60]))


def check_phrase_text(where, text, rep, allow_raw=False):
    """Checks 2 and 3 on one phrase (also used for with-lists and brand names)."""
    for ch in "()[]|\\":
        if ch in text:
            rep.error(where, "phrase %r contains %r (phrases are not regular expressions)" % (text, ch))
            return False
    if rule_text(text) != text:
        rep.error(where, "phrase %r is not a fixpoint of rule text preparation (got %r)" % (text, rule_text(text)))
        return False
    if re.search(r"[A-Z]", text):
        rep.error(where, "phrase %r has an upper-case ASCII letter" % text)
        return False
    if "\t" in text:
        rep.error(where, "phrase %r contains a tab" % text)
        return False
    return True


def split_list(value):
    return [x.strip() for x in value.split(",") if x.strip()]


# ---------------------------------------------------------------- header and section validation


def check_enum(where, key, value, allowed, rep):
    if value not in allowed:
        rep.error(where, "%s=%r not in %s" % (key, value, sorted(allowed)))


def check_header(sf, rep):
    where = sf.rel + ":1"
    h = sf.header
    k = sf.kind
    if k == "block":
        if "outcome" not in h:
            rep.error(where, "block header needs outcome=")
        else:
            check_enum(where, "outcome", h["outcome"], {"spam", "marketing", "promo", "setting"}, rep)
        if "strength" in h:
            check_enum(where, "strength", h["strength"], STRENGTHS, rep)
        if h.get("outcome") == "setting":
            if "setting" not in h or "default" not in h:
                rep.error(where, "outcome=setting needs setting= and default=")
            else:
                check_enum(where, "setting", h["setting"], SETTING_NAMES, rep)
                check_enum(where, "default", h["default"], {"OK", "PROMO", "SPAM"}, rep)
            if "escalate" in h:
                check_enum(where, "escalate", h["escalate"], {"spam"}, rep)
        elif h.get("outcome") == "spam" and ("setting" in h or "default" in h):
            check_enum(where, "setting", h.get("setting", ""), SETTING_NAMES, rep)
            check_enum(where, "default", h.get("default", ""), {"spam", "promotions"}, rep)
    if k in ("block", "protect"):
        for key in ("structural", "senders", "not_senders"):
            if key in h:
                for t in split_list(h[key]):
                    check_enum(where, key, t, SENDER_TYPES, rep)
        if "requires" in h:
            for t in split_list(h["requires"]):
                check_enum(where, "requires", t[1:] if t.startswith("!") else t, REQUIRES, rep)
    if k == "protect":
        if h.get("level", "hard") != "hard":
            rep.error(where, "level must be hard")
        if "requires_code" in h:
            check_enum(where, "requires_code", h["requires_code"], {"yes"}, rep)
        if "match" in h:
            check_enum(where, "match", h["match"], {"always"}, rep)
    if k == "keywords":
        if "weak" in h:
            for p in split_list(h["weak"]):
                check_phrase_text(where + " weak=", p, rep)
        if "letters_only" in h:
            check_enum(where, "letters_only", h["letters_only"], {"label"}, rep)
    if k == "skip":
        for key in HEADER_KEYS["skip"]:
            if key not in h or not re.fullmatch(r"[0-9]+", h[key]):
                rep.error(where, "skip header needs integer %s" % key)
    if k == "qualifier":
        if h.get("outcome") not in ("skip", "handover"):
            rep.error(where, "qualifier needs outcome=skip|handover")
    if k == "veto":
        if "reach" not in h or not (h["reach"] == "any" or re.fullmatch(r"[0-9]+", h["reach"])):
            rep.error(where, "veto needs reach=<integer>|any")
    if k == "relationship":
        if "from" not in h:
            rep.error(where, "relationship needs from=")
        else:
            for c in split_list(h["from"]):
                check_enum(where, "from", c, PROTECT_CLASSES, rep)
    if k == "settings":
        defaults = {"state_broadcast": {"PROMO", "OK", "SPAM"}, "footer_number_senders": {"on", "off"},
                    "political_rally_outcome": {"spam", "promotions"}, "charity_appeal_outcome": {"spam", "promotions"}}
        for key, allowed in defaults.items():
            if key not in h:
                rep.error(where, "settings needs %s=" % key)
            else:
                check_enum(where, key, h[key], allowed, rep)


def check_section_keys(sf, sec, rep):
    for key, v in sec.keys.items():
        where = "%s: section %s=%s" % (sf.rel, key, v[:30])
        if key == "strength":
            check_enum(where, key, v, STRENGTHS, rep)
        elif key == "role":
            check_enum(where, key, v, ROLES, rep)
            if v == "not-evidence" and sf.kind != "relationship":
                rep.error(where, "role=not-evidence only in relationship.txt")
        elif key in ("reach", "head"):
            if not re.fullmatch(r"[0-9]+", v):
                rep.error(where, "%s must be an integer" % key)
        elif key == "single":
            check_enum(where, key, v, {"reviewed"}, rep)
        elif key == "needs":
            for part in v.split("+"):
                name, _, args = part.partition(":")
                if name not in ("number", "amount", "brand-sender", "brand", "not-after", "nolink"):
                    rep.error(where, "unknown needs part %r" % part)
                if name in ("brand-sender", "brand") and args:
                    for t in args.split(","):
                        check_enum(where, "needs " + name, t, BRAND_TYPES, rep)
                if name == "brand" and not args:
                    rep.error(where, "needs=brand needs :types")
                if name == "not-after" and "words" not in sec.keys:
                    rep.error(where, "needs=not-after needs words=")
        elif key == "words":
            for w in split_list(v):
                check_phrase_text(where, w, rep)
        elif key == "with":
            for w in split_list(v):
                check_phrase_text(where, w, rep)
    if sf.kind == "relationship" and sec.phrases and sec.keys.get("role") != "not-evidence":
        rep.error(sf.rel, "relationship phrases must be in a role=not-evidence section")


# ---------------------------------------------------------------- brands and link hosts

DOMAIN_RE = re.compile(r"^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")


def read_brands(sf, generic_hosts, rep):
    brands = []
    keys = set()
    domain_owner = {}
    id_owner = {}
    for no, line in sf.lines:
        w = "%s:%d" % (sf.rel, no)
        cols = [c.strip() for c in line.split("|")]
        if len(cols) != 5:
            rep.error(w, "brand line needs 5 columns (key | type | names | domains | ids)")
            continue
        key, typ, names_c, domains_c, ids_c = cols
        if not re.fullmatch(r"[a-z0-9][a-z0-9-]*", key):
            rep.error(w, "bad brand key %r" % key)
        if key in keys:
            rep.error(w, "brand key %r used twice" % key)
        keys.add(key)
        if typ not in BRAND_TYPES:
            rep.error(w, "unknown brand type %r" % typ)
        names = []
        for name in split_list(names_c):
            if check_phrase_text(w, name, rep):
                regex, _ = compile_phrase(name)
                check_regex_policy(w, regex, rep)
                names.append({"text": name, "regex": regex})
                ws = phrase_words(name)
                if len(ws) == 1 and sum(1 for ch in ws[0] if is_letter(ch)) <= 4:
                    rep.warn(w, "brand name %r is one word of 4 letters or fewer" % name)
        domains = split_list(domains_c)
        for d in domains:
            if not DOMAIN_RE.match(d):
                rep.error(w, "bad domain %r (lower-case registrable domain)" % d)
            if d in domain_owner and domain_owner[d] != key:
                rep.error(w, "domain %r listed under two brands (%s, %s)" % (d, domain_owner[d], key))
            domain_owner[d] = key
            if d in generic_hosts:
                rep.error(w, "domain %r is also in link-hosts-generic.txt" % d)
        ids = split_list(ids_c)
        for i in ids:
            if i != i.lower():
                rep.error(w, "sender id %r is not lower case" % i)
            if not re.fullmatch(r"[a-z0-9]+", i):
                rep.warn(w, "sender id %r is not purely lower-case alphanumeric (spec 1.2)" % i)
            if i in id_owner and id_owner[i] != key:
                rep.error(w, "sender id %r listed under two brands (%s, %s)" % (i, id_owner[i], key))
            id_owner[i] = key
        if len(set(domains)) != len(domains):
            rep.error(w, "duplicate domain in one brand")
        brands.append({"key": key, "type": typ, "names": names, "domains": domains, "ids": ids})
    return brands


def read_link_hosts(sf, rep):
    hosts = []
    for no, line in sf.lines:
        w = "%s:%d" % (sf.rel, no)
        if not DOMAIN_RE.match(line):
            rep.error(w, "bad link host %r (lower-case registrable domain)" % line)
        if line in hosts:
            rep.error(w, "duplicate link host %r" % line)
        hosts.append(line)
    return hosts


# ---------------------------------------------------------------- build


def sha8(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:8]


def effective(sf, sec, key):
    if key in sec.keys:
        return sec.keys[key]
    return sf.header.get(key)


def build_family(sf, rep):
    name = sf.rel.split("/")[-1][:-4]
    for prefix in ("block-", "protect-"):
        if name.startswith(prefix):
            name = name[len(prefix):]
    kind = sf.kind
    phrases = []
    seen = {}
    for sec in sf.sections:
        check_section_keys(sf, sec, rep)
        for no, text in sec.phrases:
            w = "%s:%d" % (sf.rel, no)
            if text in seen:
                rep.error(w, "duplicate phrase %r (first at line %d)" % (text, seen[text]))
                continue
            seen[text] = no
            entry = {"id": "%s:%s" % (name, sha8(text)), "text": text}
            if sec.keys:
                entry["section"] = dict(sec.keys)
            else:
                entry["section"] = {}
            if kind == "cleanup" and text.startswith("re:"):
                regex = text[3:]
                if not regex:
                    rep.error(w, "empty re: pattern")
                check_regex_policy(w, regex, rep)
                entry["regex"] = regex
                entry["literal"] = ""
            else:
                if text.startswith("re:"):
                    rep.error(w, "re: lines are only allowed in codes/cleanup.txt")
                    continue
                if not check_phrase_text(w, text, rep):
                    continue
                regex, literal = compile_phrase(text)
                if literal == "":
                    rep.error(w, "phrase %r has no literal character (it would match almost every message)" % text)
                    continue
                check_regex_policy(w, regex, rep)
                entry["regex"] = regex
                entry["literal"] = literal
                if kind == "block":
                    check_block_phrase(sf, sec, w, text, rep)
            phrases.append(entry)
        if kind == "block":
            warn_contained(sf, sec, rep)
    header = {k: v for k, v in sf.header.items()}
    return {"file": sf.rel, "kind": kind, "name": name, "header": header, "phrases": phrases}


def check_block_phrase(sf, sec, where, text, rep):
    words = phrase_words(text)
    strength = effective(sf, sec, "strength")
    role = sec.keys.get("role", "cue")
    if strength == "strong" and len(words) == 1 and sec.keys.get("single") != "reviewed":
        rep.error(where, "single-word phrase %r in a strong family outside a single=reviewed section" % text)
    letters = sum(1 for c in words[0] if is_letter(c)) if len(words) == 1 else 0
    if len(words) == 1 and 1 <= letters <= 2 and role != "marker":
        rep.error(where, "single-word phrase %r of 2 or fewer letters (only role=marker allows it)" % text)


def warn_contained(sf, sec, rep):
    texts = [t for _, t in sec.phrases if not t.startswith("re:")]
    seqs = []
    for t in texts:
        if "^" in t or "$" in t:
            continue
        # {n} and {gap} stay in the sequence as word tokens: they are not covered by plain words
        t2 = t.strip("*").replace("{n}", " {n} ").replace("{gap}", " {gap} ").replace("~", " ")
        seqs.append((t, " " + " ".join(w for w in t2.split(" ") if w) + " "))
    for a, sa in seqs:
        for b, sb in seqs:
            if a != b and sa in sb:
                rep.warn(sf.rel, "phrase %r is contained in %r (same section): the longer one adds no match" % (a, b))


def cross_family_checks(families, rep):
    owners = {}
    for fam in families:
        if fam["kind"] not in ("block", "protect"):
            continue
        for p in fam["phrases"]:
            owners.setdefault(p["text"], []).append(fam["file"])
    for text, files in sorted(owners.items()):
        if len(files) > 1:
            rep.error(", ".join(files), "phrase %r is in more than one block/protect file" % text)


def parse_pack_file(rep):
    path = PACK_DIR / "PACK"
    props = {}
    for no, line in enumerate(path.read_text(encoding="utf-8").split("\n"), start=1):
        if not line or line.startswith("#"):
            continue
        k, sep, v = line.partition("=")
        if not sep:
            rep.error("PACK:%d" % no, "expected key=value")
        else:
            props[k] = v
    for k in ("id", "version", "format"):
        if k not in props:
            rep.error("PACK", "missing %s" % k)
    unknown = {k for k in props if k not in ("id", "version", "format") and not re.fullmatch(r"renamed\.[a-z][a-z-]*", k)}
    if unknown:
        rep.error("PACK", "unknown keys %s" % sorted(unknown))
    if "format" in props and not props["format"].isdigit():
        rep.error("PACK", "format must be an integer")
    if "id" in props and not re.fullmatch(r"[a-z]+", props["id"]):
        rep.error("PACK", "bad id")
    if "version" in props and not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", props["version"]):
        rep.error("PACK", "bad version")
    for k, v in props.items():
        if k.startswith("renamed.") and not re.fullmatch(r"[a-z][a-z-]*", v):
            rep.error("PACK", "bad family name in %s" % k)
    return props


def data_files():
    out = []
    for p in sorted(PACK_DIR.rglob("*")):
        if p.is_file():
            rel = p.relative_to(PACK_DIR).as_posix()
            if rel not in DOC_FILES:
                out.append(rel)
    return out


def build():
    rep = Report()
    props = parse_pack_file(rep)
    rels = data_files()
    digest = hashlib.sha256()
    for rel in rels:
        digest.update((PACK_DIR / rel).read_bytes())
    sources = {}
    for rel in rels:
        if rel == "PACK":
            continue
        if not rel.endswith(".txt"):
            rep.error(rel, "unexpected file in the pack (only PACK, *.txt and codes/rules.md)")
            continue
        sf = read_pack_file(rel, rep)
        if sf is not None:
            check_header(sf, rep)
            sources[rel] = sf
    generic = []
    if "spam/link-hosts-generic.txt" in sources:
        generic = read_link_hosts(sources["spam/link-hosts-generic.txt"], rep)
    brands = []
    if "spam/brands.txt" in sources:
        brands = read_brands(sources["spam/brands.txt"], set(generic), rep)
    families = []
    for rel, sf in sources.items():
        if sf.kind in PHRASE_KINDS:
            families.append(build_family(sf, rep))
    cross_family_checks(families, rep)
    settings = {}
    if "spam/settings.txt" in sources:
        settings = {k: sources["spam/settings.txt"].header[k] for k in HEADER_KEYS["settings"]
                    if k in sources["spam/settings.txt"].header}
        order = ["state_broadcast", "footer_number_senders", "political_rally_outcome", "charity_appeal_outcome"]
        settings = {k: settings[k] for k in order if k in settings}
    relationship = {"from": [], "evidence": [], "notEvidence": []}
    if "spam/relationship.txt" in sources:
        sf = sources["spam/relationship.txt"]
        relationship["from"] = split_list(sf.header.get("from", ""))
        relationship["evidence"] = split_list(sf.header.get("evidence", ""))
        seen = set()
        for sec in sf.sections:
            check_section_keys(sf, sec, rep)
            for no, text in sec.phrases:
                w = "%s:%d" % (sf.rel, no)
                if text in seen:
                    rep.error(w, "duplicate phrase %r" % text)
                    continue
                seen.add(text)
                if check_phrase_text(w, text, rep):
                    regex, _ = compile_phrase(text)
                    check_regex_policy(w, regex, rep)
                    relationship["notEvidence"].append({"id": "relationship:" + sha8(text), "text": text, "regex": regex})
    renamed = {k[len("renamed."):]: v for k, v in sorted(props.items()) if k.startswith("renamed.")}
    family_names = {f["name"] for f in families}
    for old, new in renamed.items():
        if new not in family_names:
            rep.error("PACK", "renamed.%s=%s: %s is not a family of this pack" % (old, new, new))
        if old in family_names:
            rep.error("PACK", "renamed.%s: %s is still a family of this pack" % (old, old))
    doc = {
        "id": props.get("id"),
        "version": props.get("version"),
        "format": int(props["format"]) if props.get("format", "").isdigit() else None,
        "fingerprint": digest.hexdigest(),
        "families": families,
        "brands": brands,
        "linkHostsGeneric": generic,
        "settings": settings,
        "relationship": relationship,
    }
    finance = build_finance(rep)
    if finance is not None:
        doc["finance"] = finance
    if renamed:
        doc["renamed"] = renamed
    return rep, json.dumps(doc, indent=1, ensure_ascii=False) + "\n"


# ---------------------------------------------------------------- finance stage (finance-port-spec 5.1 to 5.5)

FIN_DIR = ROOT / "rules/iran/finance"
FIN_FIXTURES = ROOT / "testdata/persian/finance"
FIN_CLASSES = {"txn", "balance", "otp-purchase", "otp-transfer", "otp-ticket", "otp-other", "login", "card-notice",
               "hold", "fee-notice", "marketing"}
FIN_KINDS = {"purchase", "bill", "card-transfer", "instant-transfer", "account-transfer", "paya", "satna", "fee", "cash",
             "cash-deposit", "batch-deposit", "reversal", "dividend", "cheque", "card", "modern-banking", "branch",
             "receive", "topup", "own-transfer", "other"}
FIN_CATEGORIES = {"FOOD", "SHOPPING", "TRANSPORTATION", "TRAVEL_HOTEL", "ENTERTAINMENT", "EDUCATION", "HOSPITAL",
                  "UTILITY_BILL", "INVESTMENT", "TRANSFER", "RECHARGE", "OTHER"}
FIN_ROLES = ["guard", "debit", "credit", "balance", "balance-not", "account"]
FIN_CHOICE_NAMES = {"dir", "kind", "event", "flag"}
FIN_TEMPLATE_KEYS = {"id", "class", "dir", "kind", "requires"}
FIN_AMT = "[0-9]{1,3}(?:[,.،][0-9]{3})+|[0-9]+"
FIN_PLACEHOLDERS = {
    "amount": "(%s)" % FIN_AMT,
    "amount:signed": "([-+](?:%s)|(?:%s)[-+])" % (FIN_AMT, FIN_AMT),
    "balance": "(-?(?:%s)-?)" % FIN_AMT,
    "account": "([iI][rR][0-9]{24}|[0-9]{2,4}(?:\\.[0-9]{1,10}){1,4}|[0-9]{4,26})",
    "card": "([0-9]{3,7}[*]{1,12}[0-9]{4,7})",
    "otp": "([0-9]{4,8})",
    "date": "([0-9]{1,4}[/.-][0-9]{1,2}[/.-][0-9]{1,4})",
    "date:md": "([0-9]{1,2}/[0-9]{1,2})",
    "date:mmdd": "([0-9]{4})",
    "time": "([0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)",
    "op": "([^\\n]+)",
    "merchant": "([^\\n]+)",
    "any": "[^\\n]*?",
    "rest": "[^\\n]*(?:\\n[^\\n]*)*",
}
FIN_UNCAPTURED = {"any", "rest"}
FIN_BAD_LITERAL = set("()[]\\|")
FIN_CHOICE_HEAD = re.compile(r"^([a-z]+):([a-z-]+)=")
FIN_SPACED_PUNCT = ":،"


def finance_text(s):
    """Spec 2.0: rule text, then collapse spaces and tabs, trim lines, drop trailing empty lines."""
    text = rule_text(s)
    lines = [re.sub(r"[ \t]+", " ", ln).strip(" ") for ln in text.split("\n")]
    while lines and lines[-1] == "":
        lines.pop()
    return "\n".join(lines)


def fin_literal_simple(text):
    return "".join("[ ]+" if c == " " else _escape(c) for c in text)


def fin_scan_line(line, where, rep):
    """Split a template line into ('c', char) and ('p', content) items; None on a syntax error."""
    items = []
    i = 0
    while i < len(line):
        c = line[i]
        if c == "{":
            j = line.find("}", i + 1)
            if j < 0 or "{" in line[i + 1:j]:
                rep.error(where, "unclosed or nested brace in %r" % line)
                return None
            items.append(("p", line[i + 1:j]))
            i = j + 1
            continue
        if c == "}" or c in FIN_BAD_LITERAL:
            rep.error(where, "character %r is not allowed outside braces" % c)
            return None
        items.append(("c", c))
        i += 1
    return items


def fin_compile_item(content, where, rep, groups, choices):
    """Regex of one {placeholder}; appends capture group names to groups. None on error."""
    if content in FIN_PLACEHOLDERS:
        if content not in FIN_UNCAPTURED:
            groups.append(content)
        return FIN_PLACEHOLDERS[content]
    head = FIN_CHOICE_HEAD.match(content)
    if head:
        name = head.group(1)
        if name not in FIN_CHOICE_NAMES:
            rep.error(where, "unknown choice name %r (allowed: %s)" % (name, sorted(FIN_CHOICE_NAMES)))
            return None
        alts = []
        for part in content[len(name) + 1:].split("|"):
            key, sep, lit = part.partition("=")
            if not sep or not lit or not re.fullmatch(r"[a-z][a-z-]*", key):
                rep.error(where, "bad choice alternative %r" % part)
                return None
            if name == "dir" and key not in ("debit", "credit"):
                rep.error(where, "dir choice keys are debit and credit, not %r" % key)
            if name == "kind" and key not in FIN_KINDS:
                rep.error(where, "unknown kind %r" % key)
            alts.append((lit, key))
        if len({lit for lit, _ in alts}) != len(alts):
            rep.error(where, "duplicate alternative text in choice %r" % name)
        if name in choices:
            rep.error(where, "choice %r used twice in one template" % name)
        choices[name] = [[lit, key] for lit, key in alts]
        groups.append(name)
        return "(%s)" % "|".join(fin_literal_simple(lit) for lit, _ in alts)
    if "|" in content:
        return "(?:%s)" % "|".join(fin_literal_simple(a) for a in content.split("|"))
    rep.error(where, "unknown placeholder {%s}" % content)
    return None


def fin_compile_line(line, where, rep, groups, choices):
    """Regex of one template line (without line breaks)."""
    items = fin_scan_line(line, where, rep)
    if items is None:
        return None
    out = []
    for idx, (kind, val) in enumerate(items):
        prev = items[idx - 1] if idx else None
        nxt = items[idx + 1] if idx + 1 < len(items) else None
        if kind == "p":
            rx = fin_compile_item(val, where, rep, groups, choices)
            if rx is None:
                return None
            out.append(rx)
            continue
        c = val
        prev_punct = prev is not None and prev[0] == "c" and prev[1] in FIN_SPACED_PUNCT
        next_punct = nxt is not None and nxt[0] == "c" and nxt[1] in FIN_SPACED_PUNCT
        if c == " ":
            optional = prev is None or nxt is None or prev[0] == "p" or nxt[0] == "p" or prev_punct or next_punct
            out.append("[ ]?" if optional else "[ ]+")
        elif c in FIN_SPACED_PUNCT:
            if prev is not None and not (prev[0] == "c" and prev[1] == " "):
                out.append("[ ]?")
            out.append(_escape(c))
            if nxt is not None and not (nxt[0] == "c" and nxt[1] == " "):
                out.append("[ ]?")
        else:
            out.append(_escape(c))
    return "".join(out)


def fin_compile_template(lines, where, rep):
    """Anchored regex over the whole finance text; returns (regex, groups, choices) or None."""
    groups, choices = [], {}
    parts = []
    for n, raw in enumerate(lines):
        opt = raw.startswith("{opt}")
        line = raw[5:] if opt else raw
        if line == "{lines}":
            frag = "(?:[^\\n]*\\n)*?" if n == 0 else "(?:\\n[^\\n]*)*?"
            parts.append(frag)
            continue
        frag = fin_compile_line(line, where, rep, groups, choices)
        if frag is None:
            return None
        if opt:
            parts.append("(?:%s\\n)?" % frag if n == 0 else "(?:\\n%s)?" % frag)
        else:
            parts.append(frag if n == 0 else "\\n" + frag)
    return "^" + "".join(parts) + "$", groups, choices


def fin_read(path, rep):
    """Read a finance file: (header pairs, [(line number, text)]) or None."""
    where = path.relative_to(ROOT).as_posix()
    raw = path.read_bytes()
    if raw.startswith(b"\xef\xbb\xbf") or b"\r" in raw:
        rep.error(where, "BOM or CR in file (LF line endings only)")
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as e:
        rep.error(where, "not UTF-8: %s" % e)
        return None
    lines = text.split("\n")
    if lines and lines[-1] == "":
        lines.pop()
    if not lines or not lines[0].startswith("#!"):
        rep.error(where + ":1", "line 1 must be the #! header")
        return None
    pairs = parse_keys(lines[0][2:], where + ":1", rep)
    if not pairs or pairs[0][0] != "kind":
        rep.error(where + ":1", "header must start with kind=")
        return None
    return where, pairs, [(n, ln) for n, ln in enumerate(lines[1:], start=2)]


def fin_split_blocks(body):
    """Group lines after the header into blocks: (line number, directive text or None, [(n, line)])."""
    blocks = []
    for n, ln in body:
        if ln.startswith("#!"):
            blocks.append((n, ln[2:].strip(), []))
        elif ln.startswith("#") or (ln.strip() == "" and not blocks):
            continue
        elif blocks:
            blocks[-1][2].append((n, ln))
        else:
            blocks.append((n, None, [(n, ln)]))
    return blocks


def fin_header_check(where, pairs, allowed, rep):
    keys = [k for k, _ in pairs]
    for k in keys:
        if k not in allowed:
            rep.error(where + ":1", "unknown header key %s" % k)
    if len(set(keys)) != len(keys):
        rep.error(where + ":1", "duplicate header key")
    h = dict(pairs)
    if not re.fullmatch(r"[0-9]+", h.get("version", "")):
        rep.error(where + ":1", "version must be an integer")
    if not h.get("purpose"):
        rep.error(where + ":1", "purpose is required")
    return h


def fin_read_bank(path, rep):
    got = fin_read(path, rep)
    if got is None:
        return None
    where, pairs, body = got
    h = fin_header_check(where, pairs, {"kind", "bank", "version", "purpose"}, rep)
    key = h.get("bank", "")
    if h.get("kind") != "finance-bank" or not re.fullmatch(r"[a-z]+", key) or path.stem != key:
        rep.error(where + ":1", "kind=finance-bank and bank=<file name> are required")
        return None
    bank = {"key": key, "name": "", "unit": "rial", "feecap": 0, "ids": [], "header": "", "ops": [], "join": {},
            "templates": []}
    seen_bank = False
    ids_seen = set()
    for n, directive, lines in fin_split_blocks(body):
        w = "%s:%d" % (where, n)
        if directive is None:
            rep.error(w, "text before the first #! line")
            continue
        word, _, rest = directive.partition(" ")
        if word == "bank":
            seen_bank = True
            kv = dict(parse_keys(rest, w, rep))
            for k in kv:
                if k not in ("name", "unit", "feecap", "ids", "header"):
                    rep.error(w, "unknown bank key %s" % k)
            bank["name"] = kv.get("name", "")
            if not bank["name"]:
                rep.error(w, "bank name is required")
            bank["unit"] = kv.get("unit", "rial")
            if bank["unit"] not in ("rial", "toman"):
                rep.error(w, "unit must be rial or toman")
            fc = kv.get("feecap", "0").replace(",", "")
            if not fc.isdigit():
                rep.error(w, "feecap must be a number")
            else:
                bank["feecap"] = int(fc)
            bank["header"] = kv.get("header", "")
            if len(bank["header"]) > 40:
                rep.error(w, "header longer than 40 characters")
            for i in kv.get("ids", "").split(","):
                if i != i.strip() or i != i.lower() or not i:
                    rep.error(w, "sender id %r must be lower case, without spaces at the ends, not empty" % i)
                if i in ids_seen:
                    rep.error(w, "duplicate sender id %r" % i)
                ids_seen.add(i)
                bank["ids"].append(i)
        elif word == "ops":
            for ln_no, ln in lines:
                text, sep, kind = ln.partition(" = ")
                if not sep or not text.strip():
                    rep.error("%s:%d" % (where, ln_no), "operation line must be '<text> = <kind>'")
                    continue
                if kind not in FIN_KINDS:
                    rep.error("%s:%d" % (where, ln_no), "unknown kind %r" % kind)
                if text == "*" and key != "pasargad":
                    rep.error("%s:%d" % (where, ln_no), "the catch-all '* = branch' is allowed only in pasargad.txt")
                if text != finance_text(text).replace("\n", " "):
                    rep.error("%s:%d" % (where, ln_no), "operation text is not in finance text form")
                bank["ops"].append([text, kind])
        elif word == "join":
            for k, v in parse_keys(rest, w, rep):
                if k not in ("purchase", "transfer"):
                    rep.error(w, "unknown join key %s" % k)
                kinds = [x for x in v.split(",") if x]
                for x in kinds:
                    if x not in FIN_KINDS:
                        rep.error(w, "unknown kind %r in join" % x)
                bank["join"][k] = kinds
        elif word == "template":
            kv = parse_keys(rest, w, rep)
            for k, _ in kv:
                if k not in FIN_TEMPLATE_KEYS:
                    rep.error(w, "unknown template key %s" % k)
            t = dict(kv)
            tid = t.get("id", "")
            if not re.fullmatch(r"[a-z0-9_]+", tid):
                rep.error(w, "template id must match [a-z0-9_]+")
            if any(x["id"] == tid for x in bank["templates"]):
                rep.error(w, "duplicate template id %r" % tid)
            cls = t.get("class", "")
            if cls not in FIN_CLASSES:
                rep.error(w, "unknown class %r" % cls)
            if t.get("dir", "") not in ("", "debit", "credit"):
                rep.error(w, "dir must be debit or credit")
            if t.get("kind", "") not in FIN_KINDS | {""}:
                rep.error(w, "unknown kind %r" % t.get("kind"))
            if t.get("requires", "") not in ("", "sender"):
                rep.error(w, "requires must be sender")
            tlines = [ln for _, ln in lines]
            if not tlines:
                rep.error(w, "template without a line")
                continue
            for ln_no, ln in lines:
                if ln != ln.strip() or "  " in ln:
                    rep.error("%s:%d" % (where, ln_no), "template line has extra spaces")
            compiled = fin_compile_template(tlines, w, rep)
            if compiled is None:
                continue
            regex, groups, choices = compiled
            check_regex_policy(w, regex, rep)
            try:
                if re.compile(regex).groups != len(groups):
                    rep.error(w, "capture group count differs from the placeholder list")
            except re.error:
                pass
            if cls == "txn" and "amount" not in groups and "amount:signed" not in groups:
                rep.error(w, "a txn template needs {amount}")
            if cls == "txn" and not t.get("dir") and "dir" not in choices and "amount:signed" not in groups:
                rep.error(w, "a txn template needs a direction ({dir:...}, dir= or a signed amount)")
            bank["templates"].append({"id": tid, "class": cls, "dir": t.get("dir", ""), "kind": t.get("kind", ""),
                                      "requires": t.get("requires", ""), "regex": regex, "groups": groups,
                                      "choices": choices})
        else:
            rep.error(w, "unknown directive #! %s" % word)
    if not seen_bank:
        rep.error(where, "missing #! bank line")
    if not bank["templates"]:
        rep.error(where, "no template")
    return bank


def fin_read_generic(path, rep):
    got = fin_read(path, rep)
    if got is None:
        return None
    where, pairs, body = got
    fin_header_check(where, pairs, {"kind", "version", "purpose"}, rep)
    out = {"guard": [], "debit": [], "credit": [], "balance": [], "balanceNot": [], "account": []}
    role = None
    for n, directive, lines in fin_split_blocks(body):
        w = "%s:%d" % (where, n)
        if directive is None or not directive.startswith("section"):
            rep.error(w, "expected '#! section role=<role>'")
            continue
        kv = dict(parse_keys(directive[len("section"):], w, rep))
        role = kv.get("role")
        if role not in FIN_ROLES:
            rep.error(w, "role must be one of %s" % FIN_ROLES)
            continue
        target = out["balanceNot" if role == "balance-not" else role]
        for ln_no, ln in lines:
            if ln != finance_text(ln) or any(ch in FIN_BAD_LITERAL for ch in ln):
                rep.error("%s:%d" % (where, ln_no), "cue %r is not in finance text form" % ln)
            elif ln in target:
                rep.error("%s:%d" % (where, ln_no), "duplicate cue %r" % ln)
            else:
                target.append(ln)
    for role_key, cues in out.items():
        if not cues:
            rep.error(where, "role %s has no cue" % role_key)
    return out


def fin_read_merchants(path, rep):
    got = fin_read(path, rep)
    if got is None:
        return []
    where, pairs, body = got
    fin_header_check(where, pairs, {"kind", "version", "purpose"}, rep)
    out = []
    seen = set()
    for n, directive, lines in fin_split_blocks(body):
        w = "%s:%d" % (where, n)
        if directive is None or not directive.startswith("section"):
            rep.error(w, "expected '#! section category=<CATEGORY>'")
            continue
        cat = dict(parse_keys(directive[len("section"):], w, rep)).get("category")
        if cat not in FIN_CATEGORIES:
            rep.error(w, "unknown category %r" % cat)
            continue
        for ln_no, ln in lines:
            lw = "%s:%d" % (where, ln_no)
            if ln in seen:
                rep.error(lw, "duplicate phrase %r" % ln)
                continue
            seen.add(ln)
            if check_phrase_text(lw, ln, rep):
                regex, _ = compile_phrase(ln)
                check_regex_policy(lw, regex, rep)
                out.append({"text": ln, "regex": regex, "category": cat})
    return out


def fin_check_fixtures(banks, rep):
    """Every template is matched by a fixture; a fixture matches only templates of its own kind of class."""
    for bank in banks:
        path = FIN_FIXTURES / (bank["key"] + ".jsonl")
        where = path.relative_to(ROOT).as_posix()
        if not path.exists():
            rep.error(where, "missing fixture file for bank %s" % bank["key"])
            continue
        compiled = [(t, re.compile(t["regex"])) for t in bank["templates"]]
        hit = set()
        ids = set()
        for n, ln in enumerate(path.read_text(encoding="utf-8").split("\n"), start=1):
            if not ln.strip():
                continue
            w = "%s:%d" % (where, n)
            try:
                row = json.loads(ln)
            except ValueError as e:
                rep.error(w, "not JSON: %s" % e)
                continue
            if row.get("id") in ids:
                rep.error(w, "duplicate fixture id %r" % row.get("id"))
            ids.add(row.get("id"))
            sender = row.get("sender", "").strip().lower()
            text = finance_text(row.get("body", ""))
            matching = [t for t, rx in compiled if (t["requires"] != "sender" or sender in bank["ids"]) and rx.match(text)]
            want = row.get("expect", {}).get("ruleId")
            if want is None:
                if matching:
                    rep.error(w, "fixture %s expects no template but %s matches" % (row.get("id"), matching[0]["id"]))
                continue
            expected = want.split(":")[-1]
            if want != "fin:%s:%s" % (bank["key"], expected):
                rep.error(w, "ruleId %r is not fin:%s:<template id>" % (want, bank["key"]))
                continue
            exp_t = next((t for t in bank["templates"] if t["id"] == expected), None)
            if exp_t is None:
                rep.error(w, "ruleId names unknown template %r" % expected)
                continue
            if not matching or matching[0]["id"] != expected:
                rep.error(w, "fixture %s: first matching template is %s, expected %s"
                          % (row.get("id"), matching[0]["id"] if matching else "none", expected))
                continue
            hit.add(expected)
            for t in matching:
                if (t["class"] == "txn") != (exp_t["class"] == "txn"):
                    rep.error(w, "fixture %s (class %s) also matches template %s of class %s"
                              % (row.get("id"), exp_t["class"], t["id"], t["class"]))
        for t in bank["templates"]:
            if t["id"] not in hit:
                rep.error(where, "no fixture for template %s" % t["id"])


def build_finance(rep):
    banks = []
    generic = {}
    merchants = []
    if not FIN_DIR.is_dir():
        return None
    for path in sorted(FIN_DIR.iterdir()):
        if path.name in ("generic.txt", "merchants.txt") or path.name == "README.md":
            continue
        if path.suffix != ".txt":
            rep.error(path.relative_to(ROOT).as_posix(), "unexpected file in rules/iran/finance")
            continue
        bank = fin_read_bank(path, rep)
        if bank is not None:
            banks.append(bank)
    if (FIN_DIR / "generic.txt").exists():
        generic = fin_read_generic(FIN_DIR / "generic.txt", rep) or {}
    else:
        rep.error("rules/iran/finance", "generic.txt is missing")
    if (FIN_DIR / "merchants.txt").exists():
        merchants = fin_read_merchants(FIN_DIR / "merchants.txt", rep)
    else:
        rep.error("rules/iran/finance", "merchants.txt is missing")
    seen = {}
    for bank in banks:
        for i in bank["ids"]:
            if i in seen and seen[i] != bank["key"]:
                rep.error("rules/iran/finance", "sender id %r is in both %s and %s" % (i, seen[i], bank["key"]))
            seen[i] = bank["key"]
    fin_check_fixtures(banks, rep)
    return {"banks": banks, "generic": generic, "merchants": merchants}


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--check", action="store_true", help="exit 1 if a check fails or the asset is stale")
    args = ap.parse_args()
    rep, text = build()
    for line in rep.warnings:
        print(line, file=sys.stderr)
    for line in rep.errors:
        print(line, file=sys.stderr)
    if rep.errors:
        print("%d error(s); asset not written" % len(rep.errors), file=sys.stderr)
        return 1
    if args.check:
        current = ASSET.read_text(encoding="utf-8") if ASSET.exists() else None
        if current != text:
            print("%s is stale: run python3 scripts/build_iran_rules.py" % ASSET.relative_to(ROOT), file=sys.stderr)
            return 1
        print("ok: %s is up to date (%d warning(s))" % (ASSET.relative_to(ROOT), len(rep.warnings)))
        return 0
    ASSET.parent.mkdir(parents=True, exist_ok=True)
    ASSET.write_text(text, encoding="utf-8", newline="\n")
    print("wrote %s (%d warning(s))" % (ASSET.relative_to(ROOT), len(rep.warnings)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
