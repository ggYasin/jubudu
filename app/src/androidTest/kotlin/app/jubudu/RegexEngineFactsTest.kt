package app.jubudu

import android.util.Log
import org.junit.Test
import java.util.regex.Pattern

/**
 * Records how ANDROID's regex engine (ICU) treats Persian text. Fact recording,
 * not assertion: each case logs "FACT name=value" under tag JubuduFacts and the
 * test fails only on an exception. See docs/regex-facts.md and the JVM twin
 * RegexEngineFactsJvmTest.
 */
class RegexEngineFactsTest {
    private val persianLetter = "س"
    private val persianDigit = "۵"
    private val arabicIndicDigit = "٥"
    private val zwnj = "‌"
    private val nbsp = " "
    private val nnbsp = " "

    private fun fact(
        name: String,
        value: Any,
    ) {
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
        fact("digit_backslash_d_matches_persian_digit_U06F5", matches("\\\\d", persianDigit))
        fact("digit_backslash_d_matches_arabic_indic_digit_U0665", matches("\\\\d", arabicIndicDigit))
        fact("digit_backslash_d_matches_ascii_5", matches("\\\\d", "5"))
        fact("word_backslash_w_matches_persian_letter", matches("\\\\w", persianLetter))
        fact("word_backslash_w_matches_persian_digit", matches("\\\\w", persianDigit))
        fact("word_backslash_w_matches_arabic_indic_digit", matches("\\\\w", arabicIndicDigit))
        fact("word_backslash_w_matches_zwnj", matches("\\\\w", zwnj))
        fact("boundary_persian_letter_then_space", finds("$persianLetter\\\\b ", "$persianLetter "))
        fact("boundary_persian_letter_then_zwnj", finds("$persianLetter\\\\b$zwnj", "$persianLetter$zwnj"))
        fact("boundary_persian_letter_then_ascii_digit", finds("$persianLetter\\\\b" + "5", "${persianLetter}5"))
        fact("space_backslash_s_matches_zwnj", matches("\\\\s", zwnj))
        fact("space_backslash_s_matches_nbsp_U00A0", matches("\\\\s", nbsp))
        fact("space_backslash_s_matches_nnbsp_U202F", matches("\\\\s", nnbsp))
        fact("case_insensitive_flag_matches_persian_letter", matches("(?i)$persianLetter", persianLetter))
        fact("case_insensitive_flag_ascii_a_matches_A", matches("(?i)a", "A"))
        fact("class_0_9_matches_persian_digit", matches("[0-9]", persianDigit))
        fact("class_0_9_matches_arabic_indic_digit", matches("[0-9]", arabicIndicDigit))
        fact("class_0_9_matches_ascii_5", matches("[0-9]", "5"))
        fact(
            "unicode_character_class_flag",
            try {
                val p = Pattern.compile("\\\\d", Pattern.UNICODE_CHARACTER_CLASS)
                "compiles;matches_persian_digit=${p.matcher(persianDigit).matches()}" +
                    ";w_matches_persian_letter=${Pattern.compile("\\\\w", Pattern.UNICODE_CHARACTER_CLASS).matcher(persianLetter).matches()}"
            } catch (e: Throwable) {
                "throws_${e.javaClass.simpleName}"
            },
        )
        fact("char_isDigit_persian_digit", Character.isDigit(persianDigit[0]))
        fact("char_isDigit_arabic_indic_digit", Character.isDigit(arabicIndicDigit[0]))
        fact("char_isLetter_persian_letter", Character.isLetter(persianLetter[0]))
        fact("char_isLetter_persian_digit", Character.isLetter(persianDigit[0]))
        fact("char_isLetter_zwnj", Character.isLetter(zwnj[0]))
        fact("char_isDigit_zwnj", Character.isDigit(zwnj[0]))
        fact("char_isWhitespace_zwnj", Character.isWhitespace(zwnj[0]))
        fact("char_isWhitespace_nbsp", Character.isWhitespace(nbsp[0]))
        fact("char_isWhitespace_nnbsp", Character.isWhitespace(nnbsp[0]))
        fact("char_isSpaceChar_nbsp", Character.isSpaceChar(nbsp[0]))
        fact("char_digit_value_persian_digit", Character.digit(persianDigit[0], 10))
    }

    @Test
    fun recordFacts() = recordAll()
}
