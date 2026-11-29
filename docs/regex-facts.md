# Regex engine facts: Android versus desktop JVM

Recorded by `RegexEngineFactsTest` (androidTest) and `RegexEngineFactsJvmTest` (unit test); both print the same `FACT name=value` lines.

- Android 14 (API 34): emulator workflow run 46278357680 on PR #3 (identical in the earlier PR runs 46267997623 and 46277687975) (AOSP x86_64), `JubuduFacts` logcat artifact `jubudu-facts-logcat-api34`.
- Android 8 (API 26): manual dispatch of the emulator workflow, run 46278353740, artifact `jubudu-facts-logcat-api26` (facts test only).
- JVM: OpenJDK 17.0.x (Temurin) `java.util.regex`, same patterns and inputs, obtained by running a standalone Java translation of the same cases (the unit test prints the same lines to stdout, but CI does not upload that output). **The JVM `\b` values are for JDK 17.** From JDK 19 on, `\b` agrees with ASCII `\w` (JDK-8264160), so `boundary_persian_letter_then_space` and `boundary_persian_letter_then_zwnj` would read false on a JDK 19+ toolchain. Re-measure if the build JDK changes.

Test characters: Persian letter seen U+0633, Persian digit U+06F5, Arabic-Indic digit U+0665, ZWNJ U+200C, no-break space U+00A0, narrow no-break space U+202F.

| Case | Android 14 (API 34) | Android 8 (API 26) | JVM 17 |
|---|---|---|---|
| `digit_backslash_d_matches_persian_digit_U06F5` | true | true | false |
| `digit_backslash_d_matches_arabic_indic_digit_U0665` | true | true | false |
| `digit_backslash_d_matches_ascii_5` | true | true | true |
| `word_backslash_w_matches_persian_letter` | true | true | false |
| `word_backslash_w_matches_persian_digit` | true | true | false |
| `word_backslash_w_matches_arabic_indic_digit` | true | true | false |
| `word_backslash_w_matches_zwnj` | true | true | false |
| `word_backslash_w_matches_tatweel_U0640` | true | true | false |
| `word_backslash_w_matches_fatha_U064E` | true | true | false |
| `word_backslash_w_matches_zwj_U200D` | true | true | false |
| `word_backslash_w_matches_rlm_U200F` | false | false | false |
| `space_backslash_s_matches_zwnj` | false | false | false |
| `space_backslash_s_matches_nbsp_U00A0` | true | true | false |
| `space_backslash_s_matches_nnbsp_U202F` | true | true | false |
| `space_backslash_s_matches_line_separator_U2028` | true | true | false |
| `space_backslash_s_matches_ideographic_space_U3000` | true | true | false |
| `class_0_9_matches_persian_digit` | false | false | false |
| `class_0_9_matches_arabic_indic_digit` | false | false | false |
| `class_0_9_matches_ascii_5` | true | true | true |
| `boundary_persian_letter_then_space` | true | true | true |
| `boundary_persian_letter_then_zwnj` | false | false | true |
| `boundary_persian_letter_then_ascii_digit` | false | false | false |
| `boundary_code_glued_to_persian_word_found_by_b_class_5` | false | false | false |
| `lookaround_code_glued_to_persian_word_found` | true | true | true |
| `ci_ascii_keyword_in_persian_text` | true | true | true |
| `ci_ascii_a_matches_A` | true | true | true |
| `ci_greek_small_sigma_matches_capital_sigma` | true | true | false |
| `ci_e_acute_matches_capital_E_acute` | true | true | false |
| `ci_ascii_k_matches_kelvin_sign_U212A` | true | true | false |
| `ci_arabic_kaf_U0643_matches_persian_keheh_U06A9` | false | false | false |
| `ci_arabic_yeh_U064A_matches_persian_yeh_U06CC` | false | false | false |
| `ci_persian_letter_matches_itself` | true | true | true |
| `unicode_character_class_flag` | throws_IllegalArgumentException | throws_IllegalArgumentException | compiles;d_matches_persian_digit=true;w_matches_persian_letter=true |
| `prop_L_matches_persian_letter` | true | true | true |
| `prop_L_matches_zwnj` | false | false | false |
| `prop_Nd_matches_persian_digit` | true | true | true |
| `prop_Nd_matches_arabic_indic_digit` | true | true | true |
| `prop_IsArabic_matches_persian_letter` | true | throws_PatternSyntaxException | true |
| `prop_InArabic_matches_persian_letter` | true | true | true |
| `prop_script_Arabic_matches_persian_letter` | true | true | true |
| `range_arabic_block_literal_chars_matches_persian_letter` | true | true | true |
| `range_arabic_block_x_escape_matches_persian_letter` | true | true | true |
| `range_arabic_block_matches_zwnj` | false | false | false |
| `linebreak_backslash_R_matches_crlf` | true | true | true |
| `linebreak_backslash_R_matches_U2028` | true | true | true |
| `dot_matches_U2028` | false | false | false |
| `dot_matches_U0085` | false | false | false |
| `horizontal_space_backslash_h_matches_nbsp` | true | true | true |
| `horizontal_space_backslash_h_matches_nnbsp` | true | true | true |
| `vertical_space_backslash_v_matches_U2028` | true | true | true |
| `lookbehind_bounded_with_persian` | true | true | true |
| `lookbehind_unbounded_with_persian` | throws_PatternSyntaxException | throws_PatternSyntaxException | compiles;finds=true |
| `possessive_quantifier_blocks_backtracking` | false | false | false |
| `atomic_group_blocks_backtracking` | false | false | false |
| `named_group` | true | true | true |
| `char_isDigit_persian_digit` | true | true | true |
| `char_isDigit_arabic_indic_digit` | true | true | true |
| `char_isLetter_persian_letter` | true | true | true |
| `char_isLetter_persian_digit` | false | false | false |
| `char_isLetter_zwnj` | false | false | false |
| `char_isDigit_zwnj` | false | false | false |
| `char_isWhitespace_zwnj` | false | false | false |
| `char_isWhitespace_nbsp` | false | false | false |
| `char_isWhitespace_nnbsp` | false | false | false |
| `char_isSpaceChar_nbsp` | true | true | true |
| `char_digit_value_persian_digit` | 5 | 5 | 5 |

## What this means

- On Android `\d` and `\w` are Unicode-aware: `\d` matches Persian and Arabic-Indic digits; `\w` matches Persian letters, digits, ZWNJ, ZWJ, tatweel and diacritics (not RLM). On the JVM both are ASCII-only. A rule tested only by JVM unit tests can behave differently on the phone. `[0-9]` is ASCII-only on both.
- `\s` matches no-break space, narrow no-break space, U+2028 and U+3000 on Android, none of them on the JVM. ZWNJ is not whitespace on either.
- `\b`: letter then space is a boundary on both. Letter then ZWNJ: no boundary on Android (ZWNJ is a word character), a boundary on JDK 17. **Letter then ASCII digit: no boundary on either engine**, so `\b[0-9]{5}\b` never finds a code glued to a Persian word (`boundary_code_glued_to_persian_word_found_by_b_class_5=false`). Use `(?<![0-9])[0-9]{5}(?![0-9])` instead (`lookaround_code_glued_to_persian_word_found=true` on both), after normalisation.
- `(?i)`: for ASCII keywords inside Persian text it works on both (`ci_ascii_keyword_in_persian_text`). Persian has no case, so it does nothing for Persian letters, and it does NOT unify Arabic and Persian letter variants (kaf U+0643 versus keheh U+06A9, yeh U+064A versus U+06CC): those need normalisation. Non-ASCII case folding differs: Android folds Unicode case (Greek sigma, e-acute, even KELVIN SIGN against k), the JVM folds ASCII only unless `UNICODE_CASE` is set.
- `Pattern.UNICODE_CHARACTER_CLASS` throws `IllegalArgumentException` on Android and compiles on the JVM: never use it.
- UNBOUNDED lookbehind (`(?<=\u0633.*)`) throws `PatternSyntaxException` on Android and compiles on the JVM: a rule can pass JVM tests and crash on the device. Lookbehind must have a bounded length (`(?<=\u0633.{0,5})` works on both).
- `\p{L}`, `\p{Nd}`, `\p{InArabic}`, `\p{script=Arabic}` and explicit ranges (`[\u0600-\u06FF]`, `[\x{0600}-\x{06FF}]`) behave the same on API 34, API 26 and the JVM in the table above, with one exception: `\p{IsArabic}` throws `PatternSyntaxException` on API 26, so do not use it; ZWNJ is neither `\p{L}` nor inside the Arabic block range (so a class built from them does not match it).
- `\R` matches CRLF and U+2028 on both; `.` does not match U+2028 or U+0085 on either.
- Possessive quantifiers and atomic groups behave the same on both; named groups work on Android.
- `Character.isDigit` / `isLetter` / `isWhitespace` agree on both.

## Rule-writing policy

1. Normalise the text first: Persian and Arabic-Indic digits to ASCII, Arabic kaf and yeh to the Persian forms, NBSP and narrow NBSP to a plain space, strip tatweel, harakat and bidi marks (U+200E, U+200F, U+061C); decide ZWNJ handling explicitly.
2. Use explicit character classes only (`[0-9]`, `[\u0600-\u06FF]`, `\p{L}`); never `\d`, `\w`, `\b` or `\s`. Delimit numbers with `(?<![0-9])` and `(?![0-9])`.
3. No unbounded lookbehind, no `UNICODE_CHARACTER_CLASS`, no `CANON_EQ`.
4. `(?i)` only for ASCII keywords.
5. Test rules on the Android engine (androidTest) as well as the JVM.
