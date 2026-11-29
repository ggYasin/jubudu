# Iran rule packs

Iranian rule packs will live here (`rules/iran/<domain>/<institution>.json`).

Conventions for this folder:

- Rule ids start with `ir-`.
- Patterns use literal Persian characters, never `\uXXXX` escapes.
- Use explicit character classes (for example `[0-9]`, `[ \t\r\n]`, `[A-Za-z0-9_]`)
  instead of `\d`, `\w`, `\b` and `\s`, which do not behave predictably on Persian text.

Patterns are matched against NORMALISED text, so write them in that normalised form:

- Arabic yeh and kaf are already Persian yeh and kaf.
- Persian and Arabic-Indic digits are already ASCII digits, so `[0-9]` is correct.
- ZWNJ and no-break space are already a plain space.
- Direction marks are already removed.

Use literal Persian letters, never `\u` escapes for visible characters. Invisible
characters should never be needed; if one is, write it as an escape with a comment.

After adding or changing a rule file, run `python3 scripts/build_default_rules.py`
to regenerate the bundled asset (see `docs/adding-rules.md`).
