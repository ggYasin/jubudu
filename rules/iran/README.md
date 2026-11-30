<!-- Jubudu Persian (Iran) rules pack: folder guide for maintainers. Generic vocabulary and public facts only. -->
# Persian (Iran) spam and code rules

This folder holds the data of the Persian rules pack: word lists that sort Iranian SMS into Inbox, Promotions and Spam,
and lists that find verification codes. The files are plain UTF-8 text. `scripts/build_iran_rules.py` compiles them into
one asset, `app/src/main/assets/rules/iran/pack.json`. The full specification is
`analysis/persian/docs/rules-port-spec.md` (section 1 for the files, section 2 for how the app uses them).

## What the files may contain
Only generic vocabulary (advertising, banking, operator and service wording that any Iranian phone receives) and public
facts about national companies (brand names, official domains, public sender ids). Never: message text, a person's
name, a local or small business, a place that points at one city district, workplace or clinic, a phone, card,
account, order or reference number, a link with a path, or a count taken from someone's inbox. A pull request that adds
any of these is rejected, even when the phrase would improve the results.

## Files

| file | what it is for |
|---|---|
| `pack/PACK` | pack identity: `id`, `version`, `format` |
| `pack/spam/protect-code.txt` | protect class: the codes pipeline found a code (header only) |
| `pack/spam/protect-contact.txt` | protect class: the sender is a contact (header only) |
| `pack/spam/protect-missedcall.txt` | protect class: operator missed-call and "reachable again" notices (anchored forms) |
| `pack/spam/protect-bank.txt` | protect class: balances and movements with an amount, login and loan notices, account words from a bank sender |
| `pack/spam/protect-order.txt` | protect class: orders, deliveries, bookings, receipts, points credited for a purchase |
| `pack/spam/protect-service.txt` | protect class: bills, government and utility notices, operator usage notices, appointments, courses, requests |
| `pack/spam/protect-public-safety.txt` | protect class: fraud warnings, police advice, floods, fire, emergencies, health screening |
| `pack/spam/block-political.txt` | block family (Spam; user setting: Spam or Promotions): elections, candidates, mobilisation, rallies |
| `pack/spam/block-charity-religious.txt` | block family (Spam; user setting: Spam or Promotions): charity and religious appeals and events |
| `pack/spam/block-vas.txt` | block family (Spam): ring-back tones, content clubs |
| `pack/spam/block-scam.txt` | block family (Spam): phishing bait with a link from a non-brand sender |
| `pack/spam/block-gambling.txt` | block family (Spam): betting; seed phrases only, commented out |
| `pack/spam/block-state-broadcast.txt` | block family (user setting): slogans, commemorations, official weeks; with a call to act: Spam |
| `pack/spam/block-operator-offer.txt` | block family (always Promotions): operator packages and charge offers |
| `pack/spam/block-marketing.txt` | block family (relationship decides Promotions or Spam): all commercial advertising |
| `pack/spam/brands.txt` | brand registry: groups senders, names and link domains into brands; listing proves no relationship |
| `pack/spam/link-hosts-generic.txt` | link hosts that never identify a brand (shorteners, messengers, app stores, gateways) |
| `pack/spam/relationship.txt` | which protect classes count as relationship evidence; opt-out confirmations that never do |
| `pack/spam/settings.txt` | default values of the user settings |
| `pack/codes/keywords.txt` | words that introduce a code |
| `pack/codes/keywords-after.txt` | words that follow a code (code-before-keyword form) |
| `pack/codes/context.txt` | context words that let the weak keyword and the code-before form count |
| `pack/codes/skip.txt` | filler words allowed between keyword and code; the header holds the gap limits |
| `pack/codes/cleanup.txt` | spans removed before matching; the only file with raw `re:` patterns |
| `pack/codes/qualifier-nonsecret.txt` | words after a keyword that name a non-secret number (tracking, national id ...) |
| `pack/codes/qualifier-handover.txt` | delivery hand-over wording (copy chip, never auto-copied) |
| `pack/codes/reject-after.txt` | a candidate followed by one of these (currency, size words) is not a code |
| `pack/codes/reject-before.txt` | a candidate preceded by one of these (the card word) is not a code |
| `pack/codes/veto-discount.txt` | discount and voucher wording that cancels a code near it |
| `pack/codes/veto-wrongcode.txt` | wrong-code and changed-PIN notices that cancel a code anywhere |
| `pack/codes/rules.md` | the structural code rules (documentation, not data) |

## File format (short form; the specification is authoritative)
- Line 1 is the machine header: `#!` followed by `key=value` pairs (`kind=...` first). The descriptive comment block
  comes directly after it.
- `#! section key=value ...` sets keys for the phrases below it, until the next section line.
- Other lines starting with `#` are comments. A phrase line may end with ` # note`.
- Phrase syntax: a space = one or more spaces; `~` = optional space (joined or split spelling); `*` at the start or end =
  the word may continue on that side; `{n}` = a run of digits; `{gap}` = up to 25 characters on one line; `^` / `$` at the
  very start / end = start / end of the message. Everything else is literal.
- `brands.txt`: `key | type | names | domains | ids`, lists comma-separated.
- `link-hosts-generic.txt`: one lower-case registrable domain per line.

## Adding or removing a phrase
1. Write the phrase as it appears AFTER normalisation (below): Persian yeh and keheh, ASCII digits, no ZWNJ (a space, or
   `~` when both joined and split spellings occur), no diacritics, lower-case Latin letters.
2. Put it in the file and section whose purpose matches. Prefer multi-word phrases; a single word in a strong (Spam)
   family needs a `single=reviewed` section and a lab measurement in the pull request description.
3. Run `python3 scripts/build_iran_rules.py`, then the unit tests; commit the data file and the regenerated asset together.
4. In the pull request, say which kind of message the phrase is for, with an invented example. Never paste a real message.
5. Removing: delete the line and rebuild. A user's own switch on that phrase is keyed by the phrase id (a hash of its
   text), so a removed phrase simply stops matching.
6. Brands: add only national companies from public sources (official site, public sender id). Inclusion needs no inbox
   evidence, because the registry never proves that the user is a customer.

## Pattern policy
- Text is normalised first (the app's Persian normaliser plus the rule fold: Arabic yeh and kaf to Persian, Persian and
  Arabic digits to ASCII, ZWNJ to a space, diacritics, tatweel and direction marks removed, hamza forms of alef to
  alef, teh marbuta to heh). Phrases are matched on that text, so they must already be in that form.
- Literal Persian letters in files, never `\u` escapes.
- Phrases are not regular expressions: `(`, `)`, `[`, `]`, `|` and `\` are refused by the build.
- Raw patterns (`re:`) exist only in `codes/cleanup.txt`. There, and in every pattern the build generates: explicit
  character classes such as `[0-9]`, `[ \t\n]`, `[A-Za-z]`; never `\d`, `\w`, `\b` or `\s`; no inline flags such as
  `(?i)` (an ASCII letter becomes `[xX]`); no unbounded lookbehind (no `*`, `+` or `{n,}` inside a lookbehind).

## Finance files (`rules/iran/finance/`)
Data of the Iranian finance extractor (specification: `analysis/persian/docs/finance-port-spec.md`, sections 5 and 2). They
are NOT part of the spam and code pack folder, but `scripts/build_iran_rules.py` compiles them into the same asset
(top-level key `finance`) and checks them in the same run. Adding a bank is one new file plus its fixtures; adding a
template variant is a few lines in the bank's file; no Kotlin changes.

| file | content |
|---|---|
| `shahr.txt`, `pasargad.txt` | one file per bank: `#! bank` (name, unit, feecap, sender ids, header line), `#! ops` (operation text = kind), `#! join`, then `#! template` blocks |
| `generic.txt` | cue words of the generic procedure, in sections `role=guard`, `debit`, `credit`, `balance`, `balance-not`, `account` |
| `merchants.txt` | merchant phrases (spam-pack phrase syntax) in sections `category=<MerchantCategory>`; national brands only |

Texts are written in finance text: Persian yeh and keheh, ASCII digits, no ZWNJ, no direction marks, single spaces, trimmed lines.
A template is one line per message line; the whole message must match, tried in file order, first match wins:

| token | meaning |
|---|---|
| literal text | itself; a space is one or more spaces, but optional next to `:`, `،`, a placeholder or a line end; `:` and `،` also accept a space on either side |
| `{amount}` `{balance}` `{amount:signed}` | grouped amount (`{balance}` may carry a minus, `{amount:signed}` needs a sign before or after) |
| `{account}` `{card}` `{otp}` | account or IBAN, masked card, 4 to 8 digits |
| `{date}` `{date:md}` `{date:mmdd}` `{time}` | Shamsi date (4- or 2-digit year), `MM/DD`, `MMDD`, `H:MM[:SS]` |
| `{op}` `{merchant}` | one line of free text, captured |
| `{any}` | any text inside the line, not captured |
| `{name:key=text\|key=text}` | choice captured as its key; `name` is `dir`, `kind`, `event` or `flag` |
| `{text\|text\|}` | uncaptured choice; an empty alternative makes it optional |
| `{opt}` at the start of a line | the whole line may be absent |
| `{lines}` alone on a line | zero or more whole lines |
| `{rest}` | the rest of the message |

Template headers: `#! template id=<id> class=<class> [dir=debit\|credit] [kind=<kind>] [requires=sender]`. Classes: `txn`,
`balance`, `otp-purchase`, `otp-transfer`, `otp-ticket`, `otp-other`, `login`, `card-notice`, `hold`, `fee-notice`,
`marketing`. `requires=sender` means the sender id must be in the bank's `ids`. Kinds are listed in the specification (5.3).

The build compiles each template to ONE anchored regular expression (the app only compiles the emitted strings) and fails on:
an unknown placeholder, class or kind, a duplicate template id or sender id, a template without a line, a header longer than
40 characters, an id with spaces at the ends, a regex outside the policy, a bank without fixtures, a template that no
fixture reaches, or a fixture that reaches a template other than the one it names (or a `txn` template when it is not a
ledger fixture). Fixtures live in `testdata/persian/finance/<bank>.jsonl`: `id`, `sender`, `body`, and
`expect.ruleId` = `fin:<bank>:<template id>` (omit it for a message no template may match). Every value is invented.
