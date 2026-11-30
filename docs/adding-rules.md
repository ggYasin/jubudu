# Adding a rule: a walkthrough

This is the hands-on companion to the [rule reference](#rule-reference) at the
end of this page, which is the field-by-field description. Here we take one real,
mis-categorized message and turn it into a shipped rule.

You do **not** need to write Kotlin, build the app, or own an Android device to
contribute a rule. Rules are JSON.

---

## 1. Find a message the app gets wrong

Two ways:

**From your own phone (best).** The audit script replays the bundled rules against
a real inbox and tells you exactly what is falling through:

```bash
python3 scripts/audit_rule_coverage.py --from-device
```

Read the **unmatched** groups and the **`generic-*` rule breakdown**: those are the
gaps. Digits are masked by default, but the output can still contain names and
URLs - read it before pasting it anywhere. Full instructions, including enabling
USB debugging, are under
[Finding missing rules](#finding-missing-rules-using-your-own-messages) below.

**From a single message.** If you just have one SMS in front of you that landed in
the wrong pill, that is enough to write a rule.

## 2. Decide what the message *is*

Before touching a regex, answer three questions:

| Question | Where it lands |
|---|---|
| Did money actually move? | a transaction (`sub_category: transaction`) |
| Is money *going to be* owed? | a reminder (`bill`, and a `due_date`) |
| Neither - it is a notice? | `important` with a descriptive sub-category |
| Unsolicited junk or phishing? | `spam` (add `sub_category: scam` when it is fraud, so the warning shows) |

Getting this wrong is the most common mistake. A "your bill of ₹1,178 is due on
10-Jun" message is a **reminder**, not a transaction - nothing has been paid yet.
A "payment failed" message is **neither**: no money moved.

## 3. Pick the file

Rules live under `rules/<region>/<domain>/<institution>.json`:

```
rules/india/banks/hdfc.json          rules/india/telecom/airtel.json
rules/india/wallets/paytm.json       rules/india/utilities/electricity.json
rules/india/ecommerce/amazon.json    rules/india/generic/transactions.json
```

Add to an existing institution file when one exists - one institution per file,
with related debit/credit/balance rules grouped together. Only create a new file
for a genuinely new institution.

Put institution-specific rules in the institution's file, not in `generic/`. The
`generic-*` rules are a deliberate last-resort safety net; every message they
catch is a rule someone hasn't written yet.

## 4. Write the rule

Say we get this (digits altered):

```
Rs.55.00 debited from HDFC Bank A/c XX9382 on 30-07-26 to VPA merchant@okhdfc.
Ref 657735305495. Avl Bal Rs.4,120.00
```

```json
{
  "id": "hdfc-upi-debit-01",
  "name": "HDFC UPI debit",
  "priority": 120,
  "match": {
    "sender_pattern": "(?i)HDFCBK",
    "body_must_contain": ["debited"],
    "body_pattern": "debited\\s+from\\s+HDFC\\s+Bank\\s+A/c\\s+[Xx*]*(\\d{4})[^\\n]{0,40}?Rs\\.?\\s*([\\d,]+(?:\\.\\d{1,2})?)",
    "guards_none": ["otp_mention", "settled_payment"]
  },
  "action": {
    "category": "important",
    "sub_category": "transaction",
    "extract": {
      "account_last4": "$1",
      "amount": "$2",
      "type": "debit",
      "bank": "HDFC Bank"
    }
  },
  "contributed_by": "your-github-username"
}
```

Points worth copying:

- **`amount` needs no parsing instructions.** The app knows that key means an
  amount and handles `1,23,456.78` itself - in the currency the message is
  written in, so a Chilean `$1.000` is a thousand pesos, not one. Same for
  `due_date`, `merchant` and `type`. See *Typed extracts* in the rule reference below.
- **`guards_none` beats hand-rolled exclusions.** `["otp_mention"]` is better than
  `body_must_not_contain: ["OTP","otp"]` - the guard is maintained centrally and
  already knows the phrasings. Guard ids come from `rules/guards.json` (the
  app's own guards) and `rules/rule_guards.json` (guards written for rules to
  use, such as `otp_mention`).
- **`priority`**: institution-specific rules sit at 100–500, generic ones ≤ 50,
  scam checks ~600. Higher wins.

## 5. Write patterns that cannot hang the app

This matters more than it sounds. Rule patterns run against **every incoming
SMS**, and a badly shaped regex does not merely run slowly - it can hang for
minutes. This project shipped one once: a pattern wrapped in `.*` took **423
seconds** on a single long message. Patterns are now validated at load and a
pattern breaking these rules is rejected and logged:

- **No leading or trailing `.*` / `[\s\S]*`.** The engine already searches
  anywhere in the body, so wrappers add nothing and are what caused the 423 s
  bug. Write `debited\s+from` - never `.*debited.*from.*`.
- **No nested unbounded quantifiers** - no `(\d+)*`, `(\s*\w*)+`.
- **Bound your gaps.** Use `[^\n]{0,40}?` rather than `.*` between two anchors.
- **No variable-length lookbehind**, and `(?i)` is the only inline flag.
- Escape literals: `A/c`, `Rs\.`, `\$`.

Sanity-check timing before you submit:

```bash
python3 scripts/audit_rule_coverage.py corpus.jsonl   # coverage + per-rule hits
```

## 6. Test it

Two things to verify, both offline:

**It matches what you meant, and nothing else.** Re-run the audit script and
confirm your message moved out of the unmatched/generic buckets, and that
coverage went up rather than sideways.

**It does not steal other messages.** The most damaging rules are over-broad
ones. Check a near-miss deliberately: for the rule above, an *OTP* message from
HDFC mentioning "debited" must not match - that is what `guards_none` is for.

If you can run the app's tests, add a fixture to the matching
`app/src/test/kotlin/app/jubudu/data/rules/*RulesTest.kt`, using a **synthetic**
message you wrote yourself, with one assertion that it matches and one that a
near-miss does not:

```bash
./gradlew testDebugUnitTest --tests "*RulesTest*"
```

Never put a real message from your own inbox in a test.

## 7. Regenerate the bundled asset

The app ships one merged file. After editing anything under `rules/`:

```bash
python3 scripts/audit_rule_coverage.py corpus.jsonl   # validates ids/patterns
python3 scripts/build_default_rules.py                # rebuilds the asset
python3 scripts/build_default_rules.py --check        # exit 1 if the asset is stale
```

`app/src/main/assets/default_rules.json` must be the union of `rules/**` - a unit
test enforces this, so commit both your rule file and the regenerated asset. Never
edit the asset by hand. The script (standard library only) keeps the legacy order
frozen in `scripts/default_rules_order.txt`; new rules are appended after it
sorted by priority; touch that file only when a rule is renamed or removed (the script warns about stale ids).

## 8. Open the PR

Include:

- what the message class is and why it was wrong before;
- a **redacted** sample (mask digits as `X`; strip names, emails, order refs);
- the coverage numbers before and after, if you ran the audit.

Never include a real account number, phone number, balance or name - in the rule,
the tests, or the PR description. Rules must contain only generic patterns and
public brand names.

---

## Other things you can contribute without writing code

| You want to… | Edit |
|---|---|
| Map a sender ID to a company | `rules/sender_ids/` (+ rebuild the `.db`, see the rule reference below) |
| Fix a wrong sender-directory entry | `rules/sender_ids/corrections.json` |
| Add a brand's colour/logo identity | `rules/brands/brands.json` |
| Categorize a merchant (e.g. a new food app) | `rules/tables/merchant_categories.json` |
| Add a courier | `rules/tables/couriers.json` |
| Add a biller | `rules/tables/billers.json` |
| Broaden a guard's phrasings | `rules/guards.json`, `rules/rule_guards.json` |
| Tune how a reminder type is recognized | `rules/tables/reminder_evidence.json` |

All of these are plain JSON with a bundled asset copy kept identical by a test.

## The Persian (Iran) pack

Spam families and verification-code word lists for Iranian messages are plain text, not JSON rules.

- **Where:** `rules/iran/pack/` (`spam/` for the block families, protect classes, brands, link hosts and settings;
  `codes/` for the code lists; `PACK` for the identity). `rules/iran/README.md` explains each file and the line
  format; the full specification is the rules port specification (sections 1 and 2).
- **The asset:** `scripts/build_iran_rules.py` compiles the folder into `app/src/main/assets/rules/iran/pack.json`
  and runs the checks (format, duplicates, single everyday words in strong families, regex policy, header fields).
  The pack never feeds `default_rules.json`.

To add a phrase:

1. Write it as it looks after normalisation: Persian yeh and keheh, ASCII digits, no ZWNJ (a space, or `~` where both
   joined and split spellings occur), lower-case Latin letters. A space is one or more spaces, `~` an optional space,
   `*` at the start or end lets the word continue, `{n}` is a digit run, `{gap}` up to 25 characters. No `( ) [ ] | \`:
   phrases are not regular expressions.
2. Put it in the file and section whose purpose matches. Prefer multi-word phrases; a single word in a strong (Spam)
   family needs a `single=reviewed` section and a lab measurement in the pull request description.
3. Rebuild and check: `python3 scripts/build_iran_rules.py` (rewrites the asset), then
   `python3 scripts/build_iran_rules.py --check` (exit code 1 on a failed check or a stale asset; CI runs it).
   Commit the data file and the regenerated asset together.
4. Run the unit tests `app.jubudu.domain.iranrules.*`; they compile every pattern, compare the Kotlin phrase
   compiler with the script's output and test spacing and word boundaries. The emulator workflow compiles every
   pattern on Android, whose regex engine differs from the JVM (`docs/regex-facts.md`).

### The code lists (verification codes)

`rules/iran/pack/codes/` holds the lists `IranCodeExtractor` (`domain/iranrules`) reads from the parsed asset; the
structural rules that are not lists are written in words in `codes/rules.md` (numbered R1 to R14 in the test fixtures).
All matching runs on rule text (normalised, folded) with strict word boundaries, so a keyword never matches inside a
longer word. What each list does:

| list | effect |
|---|---|
| `keywords.txt` | words that introduce a code. The `weak=` word (bare "code") counts only with a context word or in the label form. A section `with="<phrase>"` makes its keywords count only when that phrase is in the message |
| `context.txt` | words that enable the weak keyword and the code-before-keyword form |
| `keywords-after.txt` | words that may follow a code (`<code> ... <word>`; the word must START within 30 characters after the code) |
| `skip.txt` | filler allowed between keyword and code; the header holds the gap limits |
| `qualifier-nonsecret.txt` | words right after a keyword that name a non-secret number (tracking, national id ...): that keyword occurrence is skipped |
| `qualifier-handover.txt` | delivery hand-over: the number is returned as a hand-over (copy chip, never auto-copied) |
| `reject-after.txt`, `reject-before.txt` | a candidate directly followed (currency, size, percent) or preceded (card word) by one of these is not a code |
| `veto-*.txt` | a veto phrase before the code, or starting less than `reach` characters after it, cancels the code (`reach=any`: anywhere after; a list without a `reach` header uses 30) |
| `cleanup.txt` | spans removed before matching (links, the web-OTP form, `<#>`, the Google `G-` prefix, a trailing app hash). Its `re:` lines are the one place with raw regexes: write letters that may be upper or lower case as explicit classes (`[Hh][Tt][Tt][Pp]`), never `(?i)` |

To add a keyword or a veto phrase:

1. Write the phrase in the list's file in the same form as the other lines (rule text: Persian yeh and keheh, ASCII
   digits, a space or `~` instead of a half-space, lower-case Latin letters; `*` at an end lets the word continue).
2. Prefer a multi-word keyword over a short one; a veto phrase cancels real codes, so use the narrowest wording that
   catches the advertisement (and decide `reach`: 30 for wording that sits next to a code, `any` for notices).
3. Add fixtures to `testdata/persian/codes/fixtures.jsonl`, one line per case: `id`, `sender`, `body`, `expect`
   (`{"code":"123456","kind":"code"}` or `{"none":"<reason>"}`, a veto adds `"veto":"<list name>"`), `rules` (the
   rule numbers of `codes/rules.md` it exercises), `note`. Add a positive and a negative case, with an INVENTED body
   (fake numbers only, see `testdata/persian/README.md`).
4. Rebuild the asset (`python3 scripts/build_iran_rules.py`), then run `IranCodeExtractorTest`. The same fixture file
   runs on a device in the emulator workflow (`IranCodeExtractorAndroidTest`).

### How a decision is made (Persian pack)

`IranAnalyser` reads a message once; `IranDecider` then walks fixed steps and the first step that decides wins. Settings
change the answer INSIDE a step, never the order of the steps. The code is pure Kotlin
(`app/src/main/kotlin/app/jubudu/domain/iranrules/`), is not yet wired into the receive path, and is tested by the
invented messages in `testdata/persian/spam/decisions.jsonl` (the same file runs on the JVM and on a device).

What the analysis finds (it never decides anything):

- **Sender type** from the address: any ASCII letter is an alphanumeric id (`alpha`); a 10-digit number starting
  90-95 or 99 (after removing a `0098`, `98` or `0` prefix) is `mobile`; a number of 6 or more digits starting `1000`,
  `2000`, `3000`, `5000`, `9000`, `3333`, `2001`, `2100` or `5001` is `bulk`; 10 digits starting 1-8 is `landline`;
  everything else is `short`. All except `alpha` are "plain numbers".
- **Links** and their **domains**: `http(s)://host`, `www.host`, or a bare `host.tld` with a known ending; the domain
  is the last two labels (three after `co ac gov org net sch id`); domains in `link-hosts-generic.txt` are dropped.
- **Brands** recognised by sender id, by a name in the text, or by a domain in the text (a platform only by its own
  sender id). A brand is never a relationship by itself.
- **Protect class**: the first of `code, contact, missedcall, bank, order, public-safety, service` that applies.
- **Families that fired**, with the phrases (ids and the offsets in the original text) and the opt-out footer signal.

The steps, in order (the number is the step of the specification):

| step | what | outcome | `matchedRuleId` |
|---|---|---|---|
| 0b | the conversation says "never spam" / "all spam" | OK / SPAM | `conv:not-spam`, `conv:spam` |
| 1 | a rule of the user (given by the host) | its outcome | `user:<rule id>` |
| 2 | a protect class applies | OK | `ir:protect:<class>` |
| 3 | a strong family fired (political, charity-religious, vas, scam, gambling); a family switched to Promotions by its setting only counts as Promotions | SPAM, or PROMO when only switched families fired | `ir:family:<name>`, `ir:promo:<name>` |
| 4 | state broadcast with a cue; with a call to act it is a campaign | SPAM for a campaign, else the setting `state_broadcast` | `ir:family:<name>:campaign`, `ir:promo:<name>`, `ir:family:<name>`, `ir:ok:<name>` |
| 5 | operator offer | PROMO | `ir:promo:operator-offer` |
| 6 | marketing: one medium cue, or two weak cues, or a weak cue with the footer or a bulk/landline sender; the footer alone from a plain number counts when `footer_number_senders` is `on`. Decided: relationship gives PROMO, none gives SPAM. Not decided: the footer alone gives PROMO, a weak cue with relationship gives PROMO | SPAM or PROMO | `ir:family:marketing`, `ir:promo:marketing`, `ir:promo:marketing:marker`, `ir:promo:marketing:weak` |
| 7 | nothing decided | OK, the host's existing stages decide the category | none (null) |

The id scheme: `ir:` is the pack, then `protect`, `family` (SPAM), `promo` or `ok`, then the family or class name (the
name of the data file without `block-` or `protect-`), then an optional detail (`campaign`, `marker`, `weak`). Overrides and
user rules use `conv:` and `user:`.

The `matchedRuleId` contract (what is stored, and what readers may rely on):

- Forms: `ir:family:<name>` (SPAM), `ir:family:<name>:campaign` (SPAM), `ir:promo:<name>` and
  `ir:promo:marketing:marker` / `:weak` (PROMO), `ir:ok:<name>` (OK, state broadcast set to OK), `ir:protect:<class>` (OK),
  `conv:spam`, `conv:not-spam`, `user:<rule id>`; null at step 7. The prefix encodes the outcome. `ir:` never collides with
  the categorizer's `@...` ids, `user:` or the bundled rule ids (none contains a colon). Whoever counts "a rule says spam"
  must therefore learn `ir:family:*` and `conv:spam`.
- Ids are stable across pack updates: the name is the file name without `block-` / `protect-` and detail words do not change.
- When a pack update renames a family (`renamed.<old>=<new>` in the PACK file), stored ids keep the old name. A reader
  (the "Why is this here?" sheet, the inventory) maps an old id with `IranRuleIds.resolve(id, renamed)`, which follows the
  rename table (chains included) and leaves every other id untouched. The decision also carries the family or class that decided, the strength, the phrases
that fired and a list of reasons in the order the decider took them.

Choices where the specification was ambiguous (the reading that hides less was taken):

- The link pattern is not printed in the specification: a link is a scheme URL, `www.` host or a host with a known ending
  (a built-in list plus every ending the pack itself uses); an e-mail address is not a link; an IP address is a link
  but gives no domain.
- "A sign and digits" as an amount: the sign must not follow a digit, so a hyphenated card number is not an amount.
- Several strong families: the one named is the first of political, charity-religious, vas, scam, gambling.
- "Never spam" returns OK at step 0b as the specification's decision procedure says; the protect class the analysis found
  is still reported so the host can map the category.
- Sender type order is the listed one (a 10-digit `90...` number is mobile, not bulk).
- A phrase counts once however often it occurs. A block phrase is judged on its FIRST occurrence only (as the measured
  algorithm does); a protect phrase on any of its first 64 occurrences (this hides less).
- The `needs=not-after` window is wider than the lab's: a place word anywhere in the 25 characters before the cue rejects
  it (the lab rejects only a place word that ends right before the cue). A deliberate difference that hides less.
- A user's outcome for a whole family (`family_switch`) applies ONLY when that family is the one that decides the message,
  never merely because one of its weak phrases is present. For marketing it replaces the outcome of a deciding result
  (decided, marker only, weak with relationship); a message whose cues do not decide stays at step 7. A user outcome of OK
  means the family never fires. A user outcome on state broadcast duplicates the `state_broadcast` setting (the
  campaign case stays SPAM either way).
- A single phrase has NO outcome of its own. On a shipped phrase the user can only DISABLE it; added phrases take the
  outcome of their family. An `OUTCOME` row on a phrase (database column kept, no schema change) is ignored and reported as
  not allowed (`Rejection.OUTCOME_NOT_ALLOWED`, a dropped overlay row); an outcome on an `ADD` row is ignored. An outcome on a
  block family (`family_switch`) stays allowed.
- A sender with no ASCII letter and no digit (a name in Persian letters, an empty sender) is `alpha`.
- "Never spam" (`conv:not-spam`) returns OK but `IranDecision.decided` is false: the host's existing stages decide the
  category, exactly as at step 7 (the protect class found, if any, is in `protectClass`).
- An invalid or unknown setting value falls back to the default.

---

## What is *not* data

Some things deliberately stay in Kotlin, and a rule cannot change them: the
amount grammar, date-format normalization, merchant cleanup, how competing
reminder types are scored, transaction de-duplication, and the guardrails that
decide what becomes an account. Rules supply **knowledge**; the app supplies
**algorithms and safety**. If a fix seems to need one of those changed, say so in
an issue - it is a code change, not a rule change.

---

## Rule reference

### Rule format

Each file is a document with a `version` and a list of `rules`:

```json
{
  "version": "1.0",
  "rules": [
    {
      "id": "hdfc-debit-01",
      "name": "HDFC Bank Debit Transaction",
      "priority": 100,
      "match": {
        "sender_pattern": "(?i)HDFCBK",
        "body_pattern": "debited[^\\n]{0,40}?INR\\s*([\\d,]+(?:\\.\\d{1,2})?)[^\\n]{0,40}?a/c\\s*[Xx*]*(\\d{4})",
        "body_must_contain": ["debited"],
        "guards_none": ["otp_mention"]
      },
      "action": {
        "category": "important",
        "sub_category": "transaction",
        "extract": {
          "amount": "$1",
          "account_last4": "$2",
          "type": "debit",
          "bank": "HDFC Bank"
        }
      },
      "contributed_by": "github_username",
      "created_at": "2026-07-27T00:00:00Z"
    },
    {
      "id": "generic-otp-01",
      "name": "Generic OTP Extraction",
      "priority": 50,
      "match": {
        "body_pattern": "(?i)(?:otp|code|password)\\s*(?:is|:)?\\s*(\\d{4,8})"
      },
      "action": {
        "category": "otp",
        "extract": {
          "otp_code": "$1"
        },
        "notification": "otp_popup"
      }
    }
  ]
}
```

#### Field reference

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Unique, kebab-case, stable across releases (e.g. `sbi-credit-02`) |
| `name` | yes | Human-readable description |
| `priority` | yes | Higher wins when multiple rules match (built-in generic rules use ≤ 50) |
| `match.sender_pattern` | no | Regex matched against the normalized sender ID |
| `match.body_pattern` | no | Regex matched against the message body; capture groups feed `extract` |
| `match.body_must_contain` | no | All strings must be present (case-sensitive) |
| `match.body_must_not_contain` | no | None of these strings may be present |
| `match.body_must_not_match` | no | Regexes (default none); the rule does not apply if ANY of them is found in the body. Negative counterpart of `body_pattern`, same limits (512 characters, no leading `.*` wrapper), same normalisation of pattern and text. Use it for what substrings cannot say, e.g. `(?<![0-9])[0-9]{5}(?![0-9])` to exclude a message carrying a bare code. An invalid regex skips the rule, logged |
| `match.sender_must_not_match` | no | Regexes (default none), none of which may be found in the normalised sender; same rules as `body_must_not_match` |
| `match.guards_none` | no | Named guards that must NOT match the body - the rule does not apply if any listed guard fires. Ids come from `rules/guards.json` or `rules/rule_guards.json` (e.g. `otp_mention`, `settled_payment`); a rule naming an unknown id is skipped with a logged warning |
| `action.category` | yes | `important` \| `promotional` \| `personal` \| `otp` \| `unknown` \| `spam` |
| `action.sub_category` | no | e.g. `transaction`, `otp`, `bill`, `bank_alert`, `delivery`, `offer`, `scam`, `recharge`, `government`, `investment` |

`spam` is the category for junk the rules recognise (prize bait, phishing);
it is a sorting decision. The `scam` **sub-category** is the fraud flag:
it drives the warning treatment (security notification, link confirmation)
and may sit on any category - a phishing SMS is `spam` + `scam`, while a
suspicious message impersonating a bank you actually use can stay
`important` + `scam` so the warning shows without hiding it. Neither can
hide a verification code or a money movement: the app lifts an OTP or an
extracted transaction out of `spam` exactly as it does out of `promotional`.
| `action.extract` | no | Map of extracted keys to `$n` capture-group references or literals (`amount`, `account_last4`, `type`, `bank`, `otp_code`, `due_date`, `merchant`, …) |
| `action.extract_types` | no | Explicit types for extract keys where inference is wrong (see below) |
| `action.notification` | no | e.g. `otp_popup` |
| `contributed_by` | no | Your GitHub username |
| `created_at` | no | ISO-8601 timestamp |

Keys are **snake_case**, exactly as shown.

Regex policy (see `docs/regex-facts.md`): in every pattern field, including
the two `*_must_not_match` lists, avoid `\d \w \b \s` (Unicode-aware on
Android, ASCII on the JVM), unbounded lookbehind and `\p{IsArabic}`; write
explicit classes (`[0-9]`, `[\u0600-\u06FF]`, `\p{L}`) instead. The app
reports these as warnings when a user imports a rules file; for bundled rules
under `rules/iran/` they are ERRORS (asset tests and
`scripts/build_default_rules.py` fail).

#### Typed extracts

Every extracted value is resolved to a **typed** value exactly once by the
app, so the rule only has to say *which capture is what kind of thing* - the
parsing itself (the amount grammar, date formats, merchant cleanup) is done
by the app.

The type is **inferred from the extract key**, so the terse form above needs
no annotations:

| Extract key | Inferred type |
|---|---|
| `amount`, `balance`, `available_limit`, `total_due`, `min_due`, `total_limit` | `amount` - a written figure read under the message's currency convention: `1,23,456.78` (INR), `1.000` = one thousand for CLP, `1.000,50` for EUR. The currency comes from the marker in the message (`Rs`/`INR`/`₹`, an ISO code, `$`, `€`...), else the SIM/locale or the Settings override - see `AmountParser` / `CurrencyDetector` |
| `due_date` | `date` - `DD-MM-YY(YY)`, `DD-MMM-YY(YY)` or `YYYY-MM-DD` |
| `merchant` | `merchant` - cleaned of reference digits and trailing month/year noise |
| `type` | `transaction_type` - `debit` or `credit` |
| anything else | `text` - kept verbatim |

Where inference would be wrong, declare the type explicitly in
`action.extract_types` (values: `amount`, `date`, `merchant`,
`transaction_type`, `text`):

```json
"action": {
  "category": "important",
  "extract": { "renewal_date": "$1" },
  "extract_types": { "renewal_date": "date" }
}
```

A capture that fails to parse as its type is kept as raw text (the rule
still applies); a rule declaring an unknown type name is skipped entirely,
with a logged warning.

### Rule guidelines

- **Redact personal data.** Never include real phone numbers, full account numbers,
  names, or balances in rules, tests, or PR descriptions.
- **Be specific.** Prefer `sender_pattern` + `body_must_contain` over broad body regexes
  to avoid false positives.
- **One institution per file.** Add related rules (debit, credit, balance) to the same
  file, each with a unique `id`.
- **Test your regex.** Verify against your sample messages before submitting.
- **Write patterns that cannot hang the app.** Rule patterns run against every
  incoming SMS, and shape matters more than length: a pattern wrapped in `.*`
  once took **423 seconds** on a single long message here. Patterns are validated
  at load and rejected (with a logged warning) if they break these rules:
  - no leading/trailing `.*` or `[\s\S]*` - the engine already searches anywhere
    in the body, so a wrapper adds nothing and is what caused that bug;
  - no nested unbounded quantifiers (`(\d+)*`, `(\s*\w*)+`);
  - bound the gaps between anchors: `[^\n]{0,40}?`, not `.*`;
  - no variable-length lookbehind; `(?i)` is the only inline flag.
- **Prefer `guards_none` over hand-rolled exclusions.** `guards_none: ["otp_mention"]`
  beats `body_must_not_contain: ["OTP","otp"]` - the guard is maintained centrally.

### Sender ID database

Sender IDs (`HDFCBK`, `AMZNIN`, …) live in
`rules/sender_ids/india_sender_ids.json.gz`. Edit the JSON, then rebuild the bundled
SQLite asset:

```bash
python3 scripts/build_sender_db.py \
  rules/sender_ids/india_sender_ids.json.gz \
  app/src/main/assets/sender_ids.db
```

Commit both the JSON and the regenerated `.db` in your PR.

### Sender ID corrections

For small fixes to wrong upstream entries (e.g. a sender ID mapped to an
unrelated business), you do not need to regenerate the large `.db` asset:
add the corrected entry to
[`rules/sender_ids/corrections.json`](../rules/sender_ids/corrections.json)
and copy it to `app/src/main/assets/sender_id_corrections.json` (a unit test
keeps the two identical). Corrections are consulted before the bundled
directory, so they always win for the same normalized sender ID.

### Parser lookup tables

Beyond the message rules, the parsers consult small community-editable lookup
tables under [`rules/tables/`](../rules/tables/). Each master file is mirrored at
`app/src/main/assets/tables/` (a unit test keeps the two identical - edit the
`rules/tables/` master and copy it over):

| File | Feeds | Contents |
| --- | --- | --- |
| `merchant_categories.json` | spend categories in Finance | merchant-keyword regex → category (`FOOD`, `SHOPPING`, …), first match wins |
| `couriers.json` | delivery alerts | courier/merchant name keys (substring-matched against sender ids and bodies) and brand registered domains (matched against URL hostnames only) |
| `billers.json` | reminder type classification | known biller sender ids (literals, regex-escaped by the app), insurer name patterns, and bill-domain word patterns |
| `reminder_evidence.json` | reminder type classification | per-type scored evidence rows: `pattern` (body regex), `table_ref`/`sender_table_ref` (reuse of the `billers.json` regexes), `score`, optional `not_if_guard` (a guard id whose match suppresses the row) and `only_if_no_other_evidence`; `support` rows corroborate but can never classify alone. The threshold, tie-break order and bill-disqualifies-subscription arbitration stay in Kotlin - see the file's inline description |

The app assembles any regexes from these tables in code, so keep entries
simple: literal ids where the field says literal, and for pattern fields flat
case-insensitive fragments with word boundaries - never nested quantifiers,
never unbounded `.*` spans. Only public brand, courier, insurer, and biller
names belong here; scoring, thresholds and arbitration stay in Kotlin.

The brand identity table (`rules/brands/brands.json`) also
carries the financial-institution data used to name accounts: entries with an
`is_issuer` field are institutions, and the optional `issuer_name`,
`issuer_senders`, and `issuer_aliases` fields override the brand's display
values where the account-naming view differs from the avatar view (for
example, SBI Card messages belong to the State Bank of India account while
keeping their own avatar). `is_issuer: true` means the entry can own an
account or card (banks, wallets, provident funds); `false` marks brands that
appear in money messages only as merchants or payment channels.

### Guard library

The parsers also consult a library of named **guards** - negative knowledge
like "this phrasing means a *failed* payment" or "this is a statement notice,
not a debit" - whose patterns live in [`rules/guards.json`](../rules/guards.json)
(mirrored at `app/src/main/assets/guards/guards.json`; a unit test keeps the
two identical - edit the `rules/` master and copy it over). Each entry:

```json
{
  "id": "failed_payment",
  "description": "Failed / declined payments - never a transaction.",
  "patterns": ["(?i)\\bhas\\s+failed\\b", "(?i)\\bunsuccessful\\b"]
}
```

- `id` - stable identifier; the app binds each id to a fixed semantic
  (scrub / reject / suppress) in code. Adding a new id has no effect until
  code consults it, and removing one only disables that veto.
- `patterns` - standalone regexes; the guard fires when ANY pattern matches.
  Prefix `(?i)` for case-insensitivity.

Because guards run against every incoming message, patterns are validated at
load and unsafe ones are skipped (with a logged warning): keep each pattern
under 512 characters, never start or end it with `.*`/`[\s\S]*`, never nest
unbounded quantifiers (`(a+)+`), never use a variable-length lookbehind.
Bounded spans like `[^\n]{0,80}?` are the right way to bridge words.

What a guard *means* - where it is consulted and what happens when it fires -
stays in Kotlin. Editing `guards.json` can fix a false positive (a new
statement phrasing leaking into transactions) but cannot change semantics.

#### Referencing guards from rules: `guards_none`

A categorization rule can veto itself against named guards instead of
restating the patterns:

```json
"match": {
  "sender_pattern": "HDFCBK",
  "body_pattern": "(?i)debited[\\s\\S]{0,40}?Rs\\.?\\s*([\\d,]+)",
  "guards_none": ["otp_mention"]
}
```

means "this rule does not apply if any listed guard matches the body". Rules
may reference every `guards.json` id, plus the entries of
[`rules/rule_guards.json`](../rules/rule_guards.json) (mirrored at
`app/src/main/assets/guards/rule_guards.json`; a unit test keeps the two
identical) - guards that exist purely for rules, like `otp_mention`, which no
Kotlin call site consults. That file's id namespace is open: adding a guard
there needs no code change, so shared negative knowledge lives in one
editable entry instead of being copy-pasted across a hundred rules. The same
pattern-safety rules as `guards.json` apply, and a rule naming an unknown
guard id is skipped with a logged warning - it never fires without its veto.

`scripts/audit_rule_coverage.py` replays `guards_none` faithfully, so
coverage audits reflect exactly what the app would do.

### Brand identity table

Sender avatars for well-known brands are drawn from a curated table at
[`rules/brands/brands.json`](../rules/brands/brands.json), bundled into the APK as
`app/src/main/assets/brands.json` (a unit test keeps the two copies identical -
edit the `rules/brands/` master and copy it over). For brands without bundled
logo artwork (see below) the app renders an **original** mark from these
facts - a circular tile in the brand's published primary color, a short
monogram, and a category badge - with text color chosen by WCAG luminance so
it stays legible.

Each entry looks like:

```json
{
  "key": "hdfc",
  "name": "HDFC Bank",
  "category": "BANK",
  "color": "#004C8F",
  "monogram": "H",
  "senders": ["HDFCBK", "HDFCB"],
  "aliases": ["HDFC", "HDFC BANK"]
}
```

- `key` - unique lowercase identifier (also the bundled-logo filename key).
- `category` - one of `BANK`, `CARD`, `WALLET`, `TELECOM`, `ECOMMERCE`,
  `DELIVERY`, `GOVERNMENT`, `UTILITY`, `INVESTMENT`, `HEALTH`, `TRAVEL`, `OTHER`.
- `color` - the brand's widely-published primary color as `#RRGGBB`.
- `monogram` - 1–3 characters drawn on the tile.
- `senders` - exact sender IDs after TRAI normalization (`VM-HDFCBK` → `HDFCBK`).
- `aliases` - whole-word names matched against resolved display names.

### Bundled sender logos

The APK ships real logo artwork for 27 of the curated brands under
`app/src/main/assets/logos/` (~180 KB total, PNG, max 256 px). The images
are assembled by [`scripts/build_logo_pack.py`](../scripts/build_logo_pack.py)
`--bundle` from the latest commits of two MIT-licensed projects
([auraveni/global-bank-logos](https://github.com/auraveni/global-bank-logos)
and [cashfree/payments-icons-library](https://github.com/cashfree/payments-icons-library));
the exact commits each build used are recorded in the manifest, so the
committed asset set stays traceable.
Per-file provenance lives in `app/src/main/assets/logos/MANIFEST.md`; the
upstream MIT licence texts are reproduced in [NOTICE](../NOTICE).

On the legal position: the upstream MIT licences cover those projects'
packaging of the files - the logos themselves remain trademarks of the
banks and merchants they identify, and are bundled solely to label message
senders in your own inbox. Logos are never fetched at runtime (the app
requests no network permission); brands without bundled artwork get the
generated brand tiles described above.

The avatar fallback chain, in order: contact photo → bundled logo →
generated brand tile → category glyph → letter avatar. All of it is gated
behind *Settings → Appearance → Show logos and contact photos*, and every
avatar renders as the same circular tile across the inbox, conversations,
search, Finance and Alerts.

### Finding missing rules using your own messages

The most useful contribution is reporting which of *your* messages the app fails
to categorize. `scripts/audit_rule_coverage.py` replays the bundled rules and the
sender-ID directory against a real SMS corpus and reports exactly that. It runs on
your computer, needs no app build, and **masks all digits by default** so the
output is safe to share.

**1. Install the prerequisites**

- Python 3.8 or newer (`python3 --version`)
- `adb`, from the [Android SDK platform-tools](https://developer.android.com/tools/releases/platform-tools)
  (macOS: `brew install android-platform-tools`)
- This repository: `git clone https://github.com/ggYasin/jubudu.git && cd jubudu`

**2. Enable USB debugging on the phone**

- *Settings → About phone → Software information* and tap **Build number** seven
  times to unlock Developer options
- *Settings → Developer options → USB debugging* → on
- Connect the phone by USB and accept the "Allow USB debugging?" prompt
- Confirm it is visible: `adb devices` should list your device as `device`
  (not `unauthorized`)

**3. Run the check**

```bash
python3 scripts/audit_rule_coverage.py --from-device
```

The script reads your SMS through `adb` into memory only - it writes no copy of
your messages anywhere. Expect it to take a minute or two on a large inbox.

**4. Read the report**

- **Coverage** - the share of messages that got a confident category.
- **Per-rule hit counts** - which rules are doing the work.
- **Unmatched messages** - grouped by sender and body shape, ranked by how often
  they occur. This is the list worth reporting: the senders at the top are the
  biggest gaps.
- **`generic-*` rule breakdown** - messages caught only by the catch-all rules,
  listed per sender. Generic rules are a last-resort safety net, so anything here
  ideally deserves a sender-specific rule.

Useful flags: `--top N` (how many unmatched groups to print), `--generic-top N`
(senders listed per generic rule), `--no-generic-breakdown`, and
`--min-coverage N` (exit non-zero below a threshold, so the audit can gate CI).

**5. Share the findings**

Open an issue and paste the *unmatched
groups* and *generic breakdown* sections. Before posting, read what you are about
to share:

- Digits are masked as `X`, but **check the text anyway** - names, email
  addresses, URLs and order references are not masked.
- Never pass `--no-redact` on anything you post publicly.
- Do not attach a full corpus dump, and keep any corpus file outside this
  repository.
- Better still, send a pull request: rules are plain JSON under `rules/`, and the
  schema is documented under [Rule format](#rule-format).

Rules must contain only generic patterns and public brand/sender names - never
your account numbers, amounts or personal details.

**Auditing from a file instead of a phone**

If you already have a corpus exported as JSONL (one
`{"sender": ..., "body": ...}` object per line):

```bash
python3 scripts/audit_rule_coverage.py corpus.jsonl --min-coverage 80
```
