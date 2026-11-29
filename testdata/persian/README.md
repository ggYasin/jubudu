# Persian test corpus

`corpus.jsonl` holds one JSON object per line. Template wording of bank and
operator rows follows real public bank and operator messages. Every variable
value (names, amounts, balances, account and card numbers, IBANs, reference
numbers, links, one-time codes) and every personal or chat row is invented from
scratch. Never derive a row from a personal message.

## Schema

| field    | meaning |
|----------|---------|
| `id`     | unique, stable, lowercase kebab-case, e.g. `bank-shahr-debit-01` |
| `kind`   | `bank`, `code`, `spam`, `missedcall`, `personal` or `other` |
| `sender` | sender address as the phone would show it |
| `body`   | message text (may contain newlines and Unicode control marks) |
| `expect` | object with the facts a parser or rule should find; free-form per kind, no classification is asserted yet |
| `note`   | why the row exists |

## Privacy rules (checked by `scripts/ci/check_no_real_data.py` and `PersianCorpusTest`)

* Personal-looking mobile numbers use the fake range `+989000000001` upward
  (also as `09000000001` or `989000000001`): the 9 digits after the prefix
  start with five zeros. This range is a convention of this project: it is
  very unlikely to be assigned, but it is not a reserved range.
* Card numbers are masked or all-zero-tail and never pass the Luhn check;
  IBANs never pass mod-97.
* Links use `example.com` (keep the path shape).
* Public service short numbers and bank sender ids (`Bank Shahr`,
  `B.Pasargad`, `98200035`, ...) stay as they are.

## Adding rows

1. Append a line (keep ids unique; use the next number for the prefix).
2. Invent every value; never paste a real message, even edited.
3. Run `python3 -I scripts/ci/check_no_real_data.py` and
   `./gradlew testDebugUnitTest --tests '*PersianCorpusTest'`.

Replay into an emulator: `python3 scripts/dev/seed_persian.py --help`.
