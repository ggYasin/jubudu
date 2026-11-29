package app.jubudu.domain.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random

class PersianTextTest {
    private fun n(s: String) = PersianText.normalizeText(s)

    @Test
    fun arabicYehKafAndMaksuraFold() {
        assertThat(n("يىك")).isEqualTo("ییک")
    }

    @Test
    fun softHyphenInsidePersianWordIsRemoved() {
        val r = PersianText.normalize("\u0628\u0627\u0646\u00AD\u06A9")
        assertThat(r.text).isEqualTo("\u0628\u0627\u0646\u06A9")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 2, 4).inOrder()
    }

    @Test
    fun otherLettersUntouched() {
        val s = "ۀهیکاآ"
        assertThat(n(s)).isEqualTo(s)
    }

    @Test
    fun digitsFold() {
        assertThat(n("۰۱۲۳۴۵۶۷۸۹")).isEqualTo("0123456789")
        assertThat(n("٠١٢٣٤٥٦٧٨٩")).isEqualTo("0123456789")
        assertThat(n("١٬٢٣٤٫٥")).isEqualTo("1,234.5")
    }

    @Test
    fun spacesBecomeAsciiSpaceWithoutCollapsing() {
        assertThat(n("a‌b c d　e f")).isEqualTo("a b c d e f")
        assertThat(n("a  b")).isEqualTo("a  b")
        assertThat(n("a\nb\r\nc\td")).isEqualTo("a\nb\r\nc\td")
        assertThat(n("a b c")).isEqualTo("a b c")
    }

    @Test
    fun removedCharacters() {
        val directional = listOf(0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E)
        val isolates = listOf(0x2066, 0x2067, 0x2068, 0x2069)
        val invisible = listOf(0x061C, 0x200D, 0x200B, 0x2060, 0xFEFF, 0x00AD, 0x0640, 0x0670)
        val removed = directional + isolates + invisible + (0x064B..0x065F) + (0x06D6..0x06ED)
        for (cp in removed) {
            assertThat(n("a" + cp.toChar() + "b")).isEqualTo("ab")
        }
    }

    @Test
    fun otherScriptsAndEmojiUntouched() {
        val s = "कख Tiếng Việt 😀 ٣ café é １ १"
        // Only the Arabic-Indic digit U+0663 changes.
        assertThat(n(s)).isEqualTo(s.replace('٣', '3'))
        val plain = "कख Tiếng 😀 café é １ १ ABC"
        assertThat(n(plain)).isEqualTo(plain)
    }

    @Test
    fun fastPathReturnsSameString() {
        val s = "Your code is 123456, do not share."
        val r = PersianText.normalize(s)
        assertThat(r.text).isSameInstanceAs(s)
        assertThat(r.origIndex.toList()).isEqualTo(s.indices.toList())
    }

    @Test
    fun offsetMapOnMixedString() {
        val s = "ab‏cي۱­d"
        val r = PersianText.normalize(s)
        assertThat(r.text).isEqualTo("abcی1d")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 3, 4, 5, 7).inOrder()
        assertThat(r.origRange(2, 4)).isEqualTo(3..4)
        assertThat(r.origRange(1, 1).isEmpty()).isTrue()
        assertThat(r.origRange(0, r.text.length)).isEqualTo(0..7)
    }

    @Test
    fun offsetMapWithSurrogatePairs() {
        val s = "😀‏ك۵😀"
        val r = PersianText.normalize(s)
        assertThat(r.text).isEqualTo("😀ک5😀")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 3, 4, 5, 6).inOrder()
        assertThat(s.substring(r.origRange(2, 3).first, r.origRange(2, 3).last + 1)).isEqualTo("ك")
    }

    @Test
    fun idempotent() {
        val s = "يك۱‌‏َ x ٫"
        val once = n(s)
        assertThat(n(once)).isEqualTo(once)
    }

    @Test
    fun searchNormalisation() {
        assertThat(PersianText.normalizeForSearch("Hello, WORLD! «كار»،؛؟٪"))
            .isEqualTo("hello  world   کار     ")
        assertThat(PersianText.normalizeForSearch("ÉA-B")).isEqualTo("Éa b")
        assertThat(PersianText.normalizeForSearch("۱٬۲")).isEqualTo("1 2")
    }

    @Test
    fun randomStringsKeepInvariants() {
        val letters = "a Z0\n\t.,-\u064A\u0649\u0643\u06CC\u06A9\u06F3\u0664\u066B\u066C\u200C\u00A0\u202F\u3000"
        val invisible = "\u200E\u200F\u202A\u202E\u2066\u2069\u061C\u200D\u200B\u2060\uFEFF\u00AD\u0640"
        val marks = "\u064B\u065F\u0670\u06D6\u06ED\u0627\u0628\u0915\u1EC7\uD83D\uDE00"
        val alphabet = (letters + invisible + marks).toCharArray()
        val rnd = Random(72)
        repeat(3000) {
            val len = rnd.nextInt(40)
            val sb = StringBuilder()
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.size)]) }
            val s = sb.toString()
            val r = PersianText.normalize(s)
            assertThat(r.origIndex.size).isEqualTo(r.text.length)
            var prev = -1
            for (v in r.origIndex) {
                assertThat(v).isGreaterThan(prev)
                assertThat(v).isLessThan(s.length)
                prev = v
            }
            assertThat(PersianText.normalize(r.text).text).isEqualTo(r.text)
            assertThat(PersianText.normalizeForSearch(r.text)).isEqualTo(PersianText.normalizeForSearch(s))
        }
    }

    @Test
    fun performanceSanity() {
        val s = ("رمز يكبار ۱۲۳۴ ‏" + "abc ").repeat(60).take(1000)
        repeat(2000) { PersianText.normalize(s) }
        val runs = 5000
        val t0 = System.nanoTime()
        repeat(runs) { PersianText.normalize(s) }
        val avgMicros = (System.nanoTime() - t0) / runs / 1000.0
        assertThat(avgMicros).isLessThan(1000.0)
    }
}
