# Regex engine facts: Android versus desktop JVM

Recorded by `RegexEngineFactsTest` (androidTest) and `RegexEngineFactsJvmTest` (unit test); both print the same `FACT name=value` lines.

- Android: emulator workflow run 46265677576 (PR #3, https://github.com/ggYasin/jubudu/actions/runs/46265677576; the repository was recreated, an identical earlier run 46263834848 no longer exists), API 34 AOSP x86_64, `JubuduFacts` logcat artifact `jubudu-facts-logcat`.
- JVM: OpenJDK 17 (Temurin/OpenJDK `java.util.regex`) using the identical patterns and inputs. The values come from a standalone Java program with the same cases, because the local Gradle run of the unit test did not finish on this machine; the unit test itself passed on GitHub (Android CI, same PR, run 46265677605) but its stdout is not an artifact. Re-read them from a unit test XML report to confirm.

Test characters: Persian letter seen U+0633, Persian digit U+06F5, Arabic-Indic digit U+0665, ZWNJ U+200C, no-break space U+00A0, narrow no-break space U+202F.

| Case | Android 14 (ICU) | JVM 17 |
|---|---|---|
| `digit_backslash_d_matches_persian_digit_U06F5` | true | false |
| `digit_backslash_d_matches_arabic_indic_digit_U0665` | true | false |
| `digit_backslash_d_matches_ascii_5` | true | true |
| `word_backslash_w_matches_persian_letter` | true | false |
| `word_backslash_w_matches_persian_digit` | true | false |
| `word_backslash_w_matches_arabic_indic_digit` | true | false |
| `word_backslash_w_matches_zwnj` | true | false |
| `boundary_persian_letter_then_space` | true | true |
| `boundary_persian_letter_then_zwnj` | false | true |
| `boundary_persian_letter_then_ascii_digit` | false | false |
| `space_backslash_s_matches_zwnj` | false | false |
| `space_backslash_s_matches_nbsp_U00A0` | true | false |
| `space_backslash_s_matches_nnbsp_U202F` | true | false |
| `case_insensitive_flag_matches_persian_letter` | true | true |
| `case_insensitive_flag_ascii_a_matches_A` | true | true |
| `class_0_9_matches_persian_digit` | false | false |
| `class_0_9_matches_arabic_indic_digit` | false | false |
| `class_0_9_matches_ascii_5` | true | true |
| `unicode_character_class_flag` | throws_IllegalArgumentException | compiles;d_matches_persian_digit=true;w_matches_persian_letter=true |
| `char_isDigit_persian_digit` | true | true |
| `char_isDigit_arabic_indic_digit` | true | true |
| `char_isLetter_persian_letter` | true | true |
| `char_isLetter_persian_digit` | false | false |
| `char_isLetter_zwnj` | false | false |
| `char_isDigit_zwnj` | false | false |
| `char_isWhitespace_zwnj` | false | false |
| `char_isWhitespace_nbsp` | false | false |
| `char_isWhitespace_nnbsp` | false | false |
| `char_isSpaceChar_nbsp` | true | true |
| `char_digit_value_persian_digit` | 5 | 5 |

## What this means

- On Android `\d` and `\w` are Unicode-aware by default: `\d` matches Persian and Arabic-Indic digits, `\w` matches Persian letters, digits and ZWNJ. On the JVM they are ASCII-only. A pattern that works on the desktop JVM can therefore behave differently on the phone. `[0-9]` is ASCII-only on both.
- `\s` matches no-break space and narrow no-break space on Android, not on the JVM. ZWNJ is not whitespace on either.
- `\b`: letter then space is a boundary on both. Letter then ZWNJ: Android sees no boundary (ZWNJ is a word character there), the JVM sees one. Letter then ASCII digit: no boundary on both. Do not rely on `\b` next to ZWNJ.
- `Pattern.UNICODE_CHARACTER_CLASS` throws `IllegalArgumentException` on Android and works on the JVM: never use it in shared patterns.
- `(?i)` and `Character.isDigit/isLetter` agree on both.
- Rules must be tested on the Android engine (androidTest) as well as the JVM.
