package app.jubudu.domain.iranrules

import app.jubudu.domain.text.PersianText
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.Random
import java.util.concurrent.TimeUnit

class RuleTextTest {
    @get:Rule
    val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    @Test
    fun hamzaAlefFormsFoldToAlef() {
        assertThat(RuleText.of("أإٱ")).isEqualTo("ااا")
    }

    @Test
    fun tehMarbutaFoldsToHeh() {
        assertThat(RuleText.of("ة")).isEqualTo("ه")
    }

    @Test
    fun arabicPercentFoldsToAsciiPercent() {
        assertThat(RuleText.of("٪")).isEqualTo("%")
        assertThat(RuleText.of("٣۰٪")).isEqualTo("30%")
    }

    @Test
    fun lineSeparatorsFoldToLf() {
        assertThat(RuleText.of("a\r\nb c d")).isEqualTo("a\n\nb\nc\nd")
    }

    @Test
    fun appliesThePersianNormaliserFirst() {
        assertThat(RuleText.of("يك ۵‌ـ")).isEqualTo("یک 5 ")
    }

    @Test
    fun otherLettersAreUntouched() {
        val s = "آؤئءہەژپ abc"
        assertThat(RuleText.of(s)).isEqualTo(s)
    }

    @Test
    fun takesTheFirstThousandChars() {
        assertThat(RuleText.of("a".repeat(1500))).hasLength(1000)
    }

    @Test
    fun isIdempotentOnRandomText() {
        val alphabet = "أإٱة٪\r  يك۵٥‌ـ ab%اه"
        val rnd = Random(7)
        repeat(500) {
            val s = String(CharArray(rnd.nextInt(40)) { alphabet[rnd.nextInt(alphabet.length)] })
            val once = RuleText.of(s)
            assertThat(RuleText.of(once)).isEqualTo(once)
        }
    }

    @Test
    fun foldIsOneToOneSoPersianTextOffsetsStayValid() {
        val s = "أك ٪ة ۱‌ـx"
        val normalised = PersianText.normalize(s)
        val folded = RuleText.of(s)
        assertThat(folded).hasLength(normalised.text.length)
        assertThat(normalised.origIndex).hasLength(folded.length)
    }

    @Test
    fun everyShippedPhraseIsAFixpoint() {
        for ((text, _) in IranPackTestSupport.compilablePhrases()) {
            val plain = text.removePrefix("*").removeSuffix("*")
            assertThat(RuleText.of(plain)).isEqualTo(plain)
        }
    }
}
