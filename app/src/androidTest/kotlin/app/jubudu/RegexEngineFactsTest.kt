package app.jubudu

import android.util.Log
import org.junit.Test
import java.util.regex.Pattern

/**
 * Records how ANDROID's regex engine (ICU) treats Persian text. Fact recording,
 * not assertion: each case logs "FACT name=value" under tag JubuduFacts and the
 * test fails only on an exception. See docs/regex-facts.md and the JVM twin
 * RegexEngineFactsJvmTest (keep the two bodies identical).
 */
class RegexEngineFactsTest {
    private val persianLetter = "س"
    private val persianDigit = "۵"
    private val arabicIndicDigit = "٥"
    private val zwnj = "‌"
    private val nbsp = " "
    private val nnbsp = " "

    // One case: evaluates the block and records its value, or "throws_<Exception>".
    private fun fact(
        name: String,
        block: () -> Any,
    ) {
        val value =
            try {
                block()
            } catch (e: Throwable) {
                "throws_${e.javaClass.simpleName}"
            }
        Log.i("JubuduFacts", "FACT $name=$value")
    }

    private fun matches(
        regex: String,
        text: String,
        flags: Int = 0,
    ): Boolean = Pattern.compile(regex, flags).matcher(text).matches()

    private fun finds(
        regex: String,
        text: String,
    ): Boolean = Pattern.compile(regex).matcher(text).find()

    private fun recordAll() {
        recordDigitsWordsSpaces()
        recordBoundaries()
        recordCaseFolding()
        recordClassesAndSyntax()
        recordCharacterApi()
    }

    private fun recordDigitsWordsSpaces() {
        fact("digit_backslash_d_matches_persian_digit_U06F5") { matches("\\d", persianDigit) }
        fact("digit_backslash_d_matches_arabic_indic_digit_U0665") { matches("\\d", arabicIndicDigit) }
        fact("digit_backslash_d_matches_ascii_5") { matches("\\d", "5") }
        fact("word_backslash_w_matches_persian_letter") { matches("\\w", persianLetter) }
        fact("word_backslash_w_matches_persian_digit") { matches("\\w", persianDigit) }
        fact("word_backslash_w_matches_arabic_indic_digit") { matches("\\w", arabicIndicDigit) }
        fact("word_backslash_w_matches_zwnj") { matches("\\w", zwnj) }
        fact("word_backslash_w_matches_tatweel_U0640") { matches("\\w", "ـ") }
        fact("word_backslash_w_matches_fatha_U064E") { matches("\\w", "َ") }
        fact("word_backslash_w_matches_zwj_U200D") { matches("\\w", "‍") }
        fact("word_backslash_w_matches_rlm_U200F") { matches("\\w", "‏") }
        fact("space_backslash_s_matches_zwnj") { matches("\\s", zwnj) }
        fact("space_backslash_s_matches_nbsp_U00A0") { matches("\\s", nbsp) }
        fact("space_backslash_s_matches_nnbsp_U202F") { matches("\\s", nnbsp) }
        fact("space_backslash_s_matches_line_separator_U2028") { matches("\\s", " ") }
        fact("space_backslash_s_matches_ideographic_space_U3000") { matches("\\s", "　") }
        fact("class_0_9_matches_persian_digit") { matches("[0-9]", persianDigit) }
        fact("class_0_9_matches_arabic_indic_digit") { matches("[0-9]", arabicIndicDigit) }
        fact("class_0_9_matches_ascii_5") { matches("[0-9]", "5") }
    }

    private fun recordBoundaries() {
        fact("boundary_persian_letter_then_space") { finds("$persianLetter\\b ", "$persianLetter ") }
        fact("boundary_persian_letter_then_zwnj") { finds("$persianLetter\\b$zwnj", "$persianLetter$zwnj") }
        fact("boundary_persian_letter_then_ascii_digit") { finds(persianLetter + "\\b5", persianLetter + "5") }
        fact("boundary_code_glued_to_persian_word_found_by_b_class_5") {
            finds("\\b[0-9]{5}\\b", "کد12345")
        }
        fact("lookaround_code_glued_to_persian_word_found") {
            finds("(?<![0-9])[0-9]{5}(?![0-9])", "کد12345")
        }
    }

    private fun recordCaseFolding() {
        fact("ci_ascii_keyword_in_persian_text") { finds("(?i)otp", "کد Otp 123") }
        fact("ci_ascii_a_matches_A") { matches("(?i)a", "A") }
        fact("ci_greek_small_sigma_matches_capital_sigma") { matches("(?i)σ", "Σ") }
        fact("ci_e_acute_matches_capital_E_acute") { matches("(?i)é", "É") }
        fact("ci_ascii_k_matches_kelvin_sign_U212A") { matches("(?i)k", "K") }
        fact("ci_arabic_kaf_U0643_matches_persian_keheh_U06A9") { matches("(?i)ك", "ک") }
        fact("ci_arabic_yeh_U064A_matches_persian_yeh_U06CC") { matches("(?i)ي", "ی") }
        fact("ci_persian_letter_matches_itself") { matches("(?i)$persianLetter", persianLetter) }
    }

    private fun recordClassesAndSyntax() {
        fact("unicode_character_class_flag") {
            val d = Pattern.compile("\\d", Pattern.UNICODE_CHARACTER_CLASS)
            val w = Pattern.compile("\\w", Pattern.UNICODE_CHARACTER_CLASS)
            "compiles;d_matches_persian_digit=${d.matcher(persianDigit).matches()}" +
                ";w_matches_persian_letter=${w.matcher(persianLetter).matches()}"
        }
        fact("prop_L_matches_persian_letter") { matches("\\p{L}", persianLetter) }
        fact("prop_L_matches_zwnj") { matches("\\p{L}", zwnj) }
        fact("prop_Nd_matches_persian_digit") { matches("\\p{Nd}", persianDigit) }
        fact("prop_Nd_matches_arabic_indic_digit") { matches("\\p{Nd}", arabicIndicDigit) }
        fact("prop_IsArabic_matches_persian_letter") { matches("\\p{IsArabic}", persianLetter) }
        fact("prop_InArabic_matches_persian_letter") { matches("\\p{InArabic}", persianLetter) }
        fact("prop_script_Arabic_matches_persian_letter") { matches("\\p{script=Arabic}", persianLetter) }
        fact("range_arabic_block_literal_chars_matches_persian_letter") {
            matches("[؀-ۿ]", persianLetter)
        }
        fact("range_arabic_block_x_escape_matches_persian_letter") {
            matches("[\\x{0600}-\\x{06FF}]", persianLetter)
        }
        fact("range_arabic_block_matches_zwnj") { matches("[؀-ۿ]", zwnj) }
        fact("linebreak_backslash_R_matches_crlf") { matches("\\R", "\r\n") }
        fact("linebreak_backslash_R_matches_U2028") { matches("\\R", " ") }
        fact("dot_matches_U2028") { matches(".", " ") }
        fact("dot_matches_U0085") { matches(".", "\u0085") }
        fact("horizontal_space_backslash_h_matches_nbsp") { matches("\\h", nbsp) }
        fact("horizontal_space_backslash_h_matches_nnbsp") { matches("\\h", nnbsp) }
        fact("vertical_space_backslash_v_matches_U2028") { matches("\\v", " ") }
        fact("lookbehind_bounded_with_persian") { finds("(?<=$persianLetter.{0,5})[0-9]+", "$persianLetter 123") }
        fact("lookbehind_unbounded_with_persian") {
            val p = Pattern.compile("(?<=$persianLetter.*)[0-9]+")
            "compiles;finds=${p.matcher("$persianLetter 123").find()}"
        }
        fact("possessive_quantifier_blocks_backtracking") { matches("[0-9]++5", "12345") }
        fact("atomic_group_blocks_backtracking") { matches("(?>[0-9]+)5", "12345") }
        fact("named_group") {
            val m = Pattern.compile("(?<code>[0-9]{5})").matcher("12345")
            m.find() && m.group("code") == "12345"
        }
    }

    private fun recordCharacterApi() {
        fact("char_isDigit_persian_digit") { Character.isDigit(persianDigit[0]) }
        fact("char_isDigit_arabic_indic_digit") { Character.isDigit(arabicIndicDigit[0]) }
        fact("char_isLetter_persian_letter") { Character.isLetter(persianLetter[0]) }
        fact("char_isLetter_persian_digit") { Character.isLetter(persianDigit[0]) }
        fact("char_isLetter_zwnj") { Character.isLetter(zwnj[0]) }
        fact("char_isDigit_zwnj") { Character.isDigit(zwnj[0]) }
        fact("char_isWhitespace_zwnj") { Character.isWhitespace(zwnj[0]) }
        fact("char_isWhitespace_nbsp") { Character.isWhitespace(nbsp[0]) }
        fact("char_isWhitespace_nnbsp") { Character.isWhitespace(nnbsp[0]) }
        fact("char_isSpaceChar_nbsp") { Character.isSpaceChar(nbsp[0]) }
        fact("char_digit_value_persian_digit") { Character.digit(persianDigit[0], 10) }
    }

    @Test
    fun recordFacts() = recordAll()
}
