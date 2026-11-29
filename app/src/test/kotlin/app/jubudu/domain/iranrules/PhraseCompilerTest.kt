package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class PhraseCompilerTest {
    @get:Rule
    val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    private fun finds(
        phrase: String,
        text: String,
    ): Boolean = Pattern.compile(PhraseCompiler.compile(phrase).regex).matcher(text).find()

    private val letter = LETTER
    private val before = "(?<![$letter])"
    private val after = "(?![$letter])"

    // region golden: the Kotlin compiler reproduces the build script's regex

    @Test
    fun kotlinCompilerReproducesTheAssetRegexOfEveryPhraseAndBrandName() {
        val all = IranPackTestSupport.compilablePhrases()
        assertThat(all).isNotEmpty()
        for ((text, regex) in all) {
            assertWithMessage("phrase %s", text).that(PhraseCompiler.compile(text).regex).isEqualTo(regex)
        }
    }

    @Test
    fun kotlinCompilerReproducesTheAssetLiteralOfEveryPhrase() {
        for (f in IranPackTestSupport.asset.families) {
            for (p in f.phrases) {
                if (p.text.startsWith("re:")) continue
                assertWithMessage("phrase %s", p.text).that(PhraseCompiler.compile(p.text).literal).isEqualTo(p.literal)
            }
        }
    }

    @Test
    fun rawCleanupPatternsAreCarriedUnchanged() {
        val cleanup = IranPackTestSupport.asset.families.single { it.kind == "cleanup" }
        for (p in cleanup.phrases) if (p.text.startsWith("re:")) assertThat(p.regex).isEqualTo(p.text.removePrefix("re:"))
    }

    // endregion

    // region token semantics (exact strings of spec 1.2)

    @Test
    fun spaceCompilesToOneOrMoreWhitespaceChars() {
        assertThat(PhraseCompiler.compile("a b").regex).isEqualTo("$before[aA][ \\t\\n]+[bB]$after")
    }

    @Test
    fun tildeCompilesToOptionalWhitespace() {
        assertThat(PhraseCompiler.compile("a~b").regex).isEqualTo("$before[aA][ \\t\\n]*[bB]$after")
    }

    @Test
    fun digitsGapAndAnchors() {
        assertThat(PhraseCompiler.compile("{n}").regex).isEqualTo("(?<![0-9])[0-9]+")
        assertThat(PhraseCompiler.compile("{gap}").regex).isEqualTo("[^\\n]{0,25}?")
        assertThat(PhraseCompiler.compile("^x$").regex).isEqualTo("^[ \\t\\n]*[xX][ \\t\\n]*$")
    }

    @Test
    fun specialCharactersAreEscapedAndNoForbiddenEscapeIsUsed() {
        assertThat(PhraseCompiler.compile("a.b%").regex).isEqualTo("$before[aA]\\.[bB]%")
        for ((_, regex) in IranPackTestSupport.compilablePhrases()) {
            assertThat(regex).doesNotContain("\\d")
            assertThat(regex).doesNotContain("\\w")
            assertThat(regex).doesNotContain("\\b")
            assertThat(regex).doesNotContain("\\s")
            assertThat(regex).doesNotContain("(?i")
        }
    }

    @Test
    fun starRemovesTheBoundaryOnItsSide() {
        assertThat(PhraseCompiler.compile("تخفیف*").regex)
            .isEqualTo("(?<![$letter])تخفیف")
        assertThat(PhraseCompiler.compile("*تخفیف").regex)
            .isEqualTo("تخفیف(?![$letter])")
    }

    @Test
    fun asciiLettersMatchInEitherCase() {
        assertThat(finds("otp", "Your OTP is 1")).isTrue()
        assertThat(finds("otp", "your otp")).isTrue()
    }

    // endregion

    // region properties (spec 6.2)

    @Test
    fun everyPhraseMatchesItsOwnInstantiation() {
        for ((text, _) in IranPackTestSupport.compilablePhrases()) {
            for (inst in instantiations(text)) {
                assertWithMessage("phrase %s on %s", text, inst).that(finds(text, wrap(text, inst))).isTrue()
            }
        }
    }

    @Test
    fun everyPhraseMatchesInEveryLetterFormTheNormaliserFolds() {
        val variants =
            listOf(
                'ی' to listOf('ي', 'ى'),
                'ک' to listOf('ك'),
                'ا' to listOf('أ', 'إ', 'ٱ'),
                'ه' to listOf('ة', 'ۀ'),
                '%' to listOf('٪'),
            )
        for ((text, _) in IranPackTestSupport.compilablePhrases()) {
            val inst = IranPackTestSupport.instantiate(text, optionalSpace = " ")
            for ((canonical, forms) in variants) {
                if (canonical !in inst) continue
                for (form in forms) {
                    val variant = wrap(text, inst.replace(canonical, form))
                    assertWithMessage("phrase %s with U+%s", text, form.code.toString(16))
                        .that(finds(text, RuleText.of(variant)))
                        .isTrue()
                }
            }
            val zwnj = wrap(text, IranPackTestSupport.instantiate(text, optionalSpace = "‌", space = "‌"))
            assertWithMessage("phrase %s with ZWNJ", text).that(finds(text, RuleText.of(zwnj))).isTrue()
            val digits = wrap(text, inst.replace("123", "۱۲۳"))
            assertWithMessage("phrase %s with Persian digits", text).that(finds(text, RuleText.of(digits))).isTrue()
        }
    }

    @Test
    fun aPhraseDoesNotMatchInsideALongerWord() {
        for ((text, _) in IranPackTestSupport.compilablePhrases()) {
            val core = text.removePrefix("^").removeSuffix("$")
            val first = core.removePrefix("*").firstOrNull() ?: continue
            val last = core.removeSuffix("*").lastOrNull() ?: continue
            val inst = IranPackTestSupport.instantiate(text, optionalSpace = " ")
            if (!core.startsWith("*") && PhraseCompiler.isLetter(first) && !text.startsWith("^")) {
                assertWithMessage("phrase %s glued on the left", text).that(finds(text, "ک$inst")).isFalse()
                assertWithMessage("phrase %s glued on the left (Latin)", text).that(finds(text, "z$inst")).isFalse()
            }
            if (!core.endsWith("*") && PhraseCompiler.isLetter(last) && !text.endsWith("$")) {
                assertWithMessage("phrase %s glued on the right", text).that(finds(text, inst + "ک")).isFalse()
                assertWithMessage("phrase %s glued on the right (Latin)", text).that(finds(text, inst + "z")).isFalse()
            }
        }
    }

    @Test
    fun boundariesAcceptDigitsPunctuationAndSpacesNextToAPhrase() {
        val word = "حراج"
        assertThat(finds(word, "5$word")).isTrue()
        assertThat(finds(word, "$word:")).isTrue()
        assertThat(finds(word, "($word)")).isTrue()
        assertThat(finds(word, "x $word x")).isTrue()
        assertThat(finds(word, "ک$word")).isFalse()
    }

    @Test
    fun aStarredPhraseMatchesInsideALongerWord() {
        assertThat(finds("*تخفیف*", "باتخفیفها")).isTrue()
    }

    @Test
    fun flexibleSpacing() {
        val joined = "قرعهکشی"
        for (t in listOf("قرعهکشی", "قرعه کشی", "قرعه\nکشی", "قرعه\t  کشی")) {
            assertThat(finds("قرعه~کشی", t)).isTrue()
        }
        assertThat(finds("قرعه~کشی", joined)).isTrue()
        // a plain space needs at least one whitespace char and accepts many
        assertThat(finds("قرعه کشی", joined)).isFalse()
        assertThat(finds("قرعه کشی", "قرعه   کشی")).isTrue()
    }

    @Test
    fun gapIsLimitedToTwentyFiveCharsOnOneLine() {
        assertThat(finds("a{gap}b", "a" + "x".repeat(25) + "b")).isTrue()
        assertThat(finds("a{gap}b", "a" + "x".repeat(26) + "b")).isFalse()
        assertThat(finds("a{gap}b", "a\nb")).isFalse()
    }

    @Test
    fun digitRunMatchesAsciiDigitsOnly() {
        assertThat(finds("x~{n}", "x 12345")).isTrue()
        assertThat(finds("x~{n}", "x ۱۲")).isFalse()
    }

    @Test
    fun anchorsMatchTheStartAndEndOfTheMessage() {
        assertThat(finds("^سلام", "  سلام دوست")).isTrue()
        assertThat(finds("^سلام", "x سلام")).isFalse()
        assertThat(finds("لغو 11$", "x لغو 11 \n")).isTrue()
        assertThat(finds("لغو 11$", "x لغو 11 y")).isFalse()
    }

    // endregion

    private fun instantiations(text: String): List<String> =
        listOf(
            IranPackTestSupport.instantiate(text, optionalSpace = ""),
            IranPackTestSupport.instantiate(text, optionalSpace = " "),
            IranPackTestSupport.instantiate(text, optionalSpace = "  ", space = "\n \t"),
        )

    /** Puts [inst] where the phrase can match: between spaces, or alone when anchored. */
    private fun wrap(
        text: String,
        inst: String,
    ): String {
        val left = if (text.startsWith("^")) "" else " "
        val right = if (text.endsWith("$")) "" else " "
        return left + inst + right
    }

    private companion object {
        const val LETTER = PhraseCompiler.LETTER_CLASS
    }
}
