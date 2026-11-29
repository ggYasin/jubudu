<!-- Jubudu Persian (Iran) rules pack: the structural code rules (documentation, not data; not shipped as
     an asset). Generic description only: no message text, no names, no numbers from anyone's inbox.
     Bracketed figures are aggregate lab measurements on labelled sets. -->
# Codes pipeline: structural rules (pack v2; v1 rules unchanged, rule 11 added)

All matching runs on normalised text. The lists named here are the data files in this folder; this file describes only
what is not a list. Numbers in brackets are the lab measurements that justified the rule (truth set 1,200 messages,
audit set 304 messages; private lab reports).

1. **Per-conversation override.** A conversation marked "never retrieve code" returns nothing (hook; not exercised here).
2. **Cleanup** (`cleanup.txt`), applied in file order: the web-OTP form `@domain #code` loses the domain and the `#` first,
   then the `<#>` prefix, links, a Google `G-` prefix, and a trailing 11-character app hash.
3. **Keyword occurrences** (`keywords.txt`): every phrase has strict boundaries, so a keyword never matches inside a longer
   word (the bank-login notices where the word for code sits inside the word for banking). Glued spellings that real
   senders use are separate entries (code+confirm, PIN+second, one-time+PIN, both joined and split).
4. **Non-secret qualifier** (`qualifier-nonsecret.txt`): if one of these follows the keyword (tracking, national id, branch,
   order, voucher, USSD target "to <number>", first-PIN of a card ...), that occurrence is skipped and the next keyword is
   tried. `qualifier-handover.txt` (delivery hand-over) returns the code with outcome `handover`: a copy chip, never
   auto-copied, never a code notification.
5. **Weak keyword needs context.** The bare word for code (header `weak=`) counts only when the message holds a context
   word (`context.txt`: confirm, login, confidential, one-time, activation, do-not-share wording, `@`, Latin code words ...),
   or when the message is a label form: the keyword starts the message, at most three words and 25 characters (no digit, same line) follow, then a colon
   (e.g. "<brand> code: NNNNN"). This rule removed most false codes (order numbers, referral ids, loyalty and voucher
   numbers, article ids in chats) [truth fp 102 -> 9 together with rule 9].
6. **Filler between keyword and code.** Words in `skip.txt` are free; other words (brand names) are tolerated up to
   `max_unknown_words` (3), up to `max_unknown_words_with_context` (6) when the gap itself holds a context word, and up to
   `max_unknown_words_before_colon` (8) when the gap ends with a colon. The first candidate must start within `window`
   (70) characters. Scanning stops when the gap contains another keyword (so a national id after "national id" is never
   reached from an earlier keyword).
7. **Candidate rejection**: must contain a digit; digits-only 4-10 long; codes with letters need 4-24 characters, at least
   two digits and a gap without unknown words or ending with a colon; not preceded or followed by `*` or `#` (USSD) except
   the web-OTP form; not part of a date or time (`/` or `:` next to digits) or an amount (`,` next to digits); not an
   Iranian mobile or Tehran landline number; not directly followed by an entry of `reject-after.txt` (currency and size
   words); not part of a masked card (`-*`, `*-`); not glued to `@` or a dot inside a word. Hyphens are removed from the
   copied value (`NNN-NNN` copies as `NNNNNN`).
8. **Code-before-keyword form** (`keywords-after.txt`): `<code>` then, within 30 characters with no digit and no colon, a
   keyword; only when the message holds a context word. The English `Use NNN NNN to verify` form is joined.
9. **Bare-number form**: a message that is only a bank header in asterisks and a 4-8 digit number is a code (a bank that
   sends only the number). Without the header a bare number is not a code [24 repeated bare numbers in the audit set].
10. **Positional veto** (`veto-*.txt`): a veto phrase cancels the code when it occurs before the code or within the file's
    `reach` characters after it (`reach=30` for discount and voucher wording, `reach=any` for wrong-code and changed-PIN
    notices). A login code followed later by an advertisement survives [8 truth misses fixed].

11. **Letters-only codes (v2, decision 10).** `keywords.txt` header `letters_only=label`: a candidate made only of
    letters (6-16, all lower or all upper case) is a code only in an explicit label form: the gap after the keyword ends
    with a colon, or the token is the last token of the message; never right after `=`, `/`, `?`, `&`, `.` or `@` (link
    parameters). Gap limits as in rule 6. [holdout2: the one missed code (a letters-only consent code) found; truth and
    audit sets unchanged]

Order of evaluation: override, cleanup, keyword occurrences in text order (rules 4-7), code-before-keyword (8), bare
number (9), veto (10). The first code found is returned.

## v2.1 additions
12. **Conditional keyword** (`keywords.txt`, section key `with="<phrase>"`): a keyword in such a section counts only
    when the message also contains the phrase (the bank "ticket" word is a keyword only in a "security ticket" notice).
    The gap stop of rule 6 uses only the keywords active for the message (an inactive conditional keyword never stops a
    scan: the "ticket recovery code" message keeps its code).
13. **Reject-before** (`reject-before.txt`): a candidate whose preceding text, after removing spaces and an opening
    bracket, ends with one of these phrases (the card word) is not a code; scanning continues with the next candidate.
    [holdout3: the one false code (a card's last four digits in a "second password service activated" notice) removed;
    no loss on any code set]
14. Text is the app normaliser plus the rule fold (the lab engine); `تأیید` duplicates removed from context and skip
    lists (the fold makes them identical to `تایید`).
