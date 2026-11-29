package app.jubudu.domain.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random

class PersianTextTest {
    private fun n(s: String) = PersianText.normalizeText(s)

    @Test
    fun arabicYehKafAndMaksuraFold() {
        assertThat(n("\u064A\u0649\u0643")).isEqualTo("\u06CC\u06CC\u06A9")
    }

    @Test
    fun hehWithYehAboveFoldsLikeItsDecomposedSpelling() {
        assertThat(n("\u06C0")).isEqualTo("\u0647")
        assertThat(n("\u0647\u0654")).isEqualTo("\u0647")
        assertThat(n("\u062E\u0627\u0646\u06C0")).isEqualTo(n("\u062E\u0627\u0646\u0647\u0654"))
    }

    @Test
    fun otherLettersUntouched() {
        val s = "\u0647\u06CC\u06A9\u0627\u0622\u0629\u0623\u0625\u0624\u0626\u0621\u06C1\u06D5\u0671\u0698\u067E"
        assertThat(n(s)).isEqualTo(s)
    }

    @Test
    fun softHyphenInsidePersianWordIsRemoved() {
        val r = PersianText.normalize("\u0628\u0627\u0646\u00AD\u06A9")
        assertThat(r.text).isEqualTo("\u0628\u0627\u0646\u06A9")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 2, 4).inOrder()
    }

    @Test
    fun persianDigitsFold() {
        assertThat(n("\u06F0\u06F1\u06F2\u06F3\u06F4\u06F5\u06F6\u06F7\u06F8\u06F9")).isEqualTo("0123456789")
    }

    @Test
    fun arabicIndicDigitsAndSeparatorsFold() {
        assertThat(n("\u0660\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668\u0669")).isEqualTo("0123456789")
        assertThat(n("\u0661\u066C\u0662\u0663\u0664\u066B\u0665")).isEqualTo("1,234.5")
    }

    @Test
    fun eachSpaceSeparatorBecomesOneAsciiSpace() {
        val spaces = listOf("\u200C", "\u00A0", "\u202F", "\u1680", "\u2000", "\u2003", "\u200A", "\u205F", "\u3000")
        for (sp in spaces) {
            assertThat(n("a${sp}b")).isEqualTo("a b")
        }
    }

    @Test
    fun spaceRunsAreNotCollapsed() {
        assertThat(n("a\u00A0\u00A0\u200Cb")).isEqualTo("a   b")
    }

    @Test
    fun lineBreaksAndTabsStay() {
        assertThat(n("a\nb\r\nc\td")).isEqualTo("a\nb\r\nc\td")
        assertThat(n("a\u2028b\u2029c\u0085d")).isEqualTo("a\u2028b\u2029c\u0085d")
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
    fun scriptsAndSymbolsOutsidePersianPassThrough() {
        val s = "\u0915\u0916\u0967 Ti\u1EBFng Vi\u1EC7t \uD83D\uDE00 \u2764\uFE0F caf\u00E9 e\u0301 \uFF11 1\u20E3 ABC"
        assertThat(n(s)).isEqualTo(s)
    }

    @Test
    fun fastPathReturnsSameStringWithLazyIdentityMap() {
        val s = "Your code is 123456, do not share."
        val r = PersianText.normalize(s)
        assertThat(r.text).isSameInstanceAs(s)
        assertThat(PersianText.normalizeText(s)).isSameInstanceAs(s)
        assertThat(r.origIndex.toList()).isEqualTo(s.indices.toList())
    }

    @Test
    fun offsetMapOnMixedString() {
        val s = "ab\u200Fc\u064A\u06F1\u00ADd"
        val r = PersianText.normalize(s)
        assertThat(r.text).isEqualTo("abc\u06CC1d")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 3, 4, 5, 7).inOrder()
        assertThat(r.origRange(2, 4)).isEqualTo(3..4)
        assertThat(r.origRange(1, 1).isEmpty()).isTrue()
        assertThat(r.origRange(0, r.text.length)).isEqualTo(0..7)
    }

    @Test
    fun offsetMapWithSurrogatePairs() {
        val s = "\uD83D\uDE00\u200F\u0643\u06F5\uD83D\uDE00"
        val r = PersianText.normalize(s)
        assertThat(r.text).isEqualTo("\uD83D\uDE00\u06A95\uD83D\uDE00")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 3, 4, 5, 6).inOrder()
        assertThat(r.origRange(2, 3)).isEqualTo(3..3)
    }

    @Test
    fun removalsAtStartEndAndInRuns() {
        assertThat(PersianText.normalize("\u200F\u200Fab").origIndex.toList()).containsExactly(2, 3).inOrder()
        assertThat(PersianText.normalize("ab\u200F\u200F").origIndex.toList()).containsExactly(0, 1).inOrder()
        assertThat(PersianText.normalize("a\u200F\u064E\u00ADb").origIndex.toList()).containsExactly(0, 4).inOrder()
        val onlyRemoved = PersianText.normalize("\u200F\u064E")
        assertThat(onlyRemoved.text).isEmpty()
        assertThat(onlyRemoved.origIndex).isEmpty()
        assertThat(onlyRemoved.origRange(0, 0).isEmpty()).isTrue()
    }

    @Test
    fun emptyInput() {
        val r = PersianText.normalize("")
        assertThat(r.text).isEmpty()
        assertThat(r.origIndex).isEmpty()
        assertThat(r.origRange(0, 0).isEmpty()).isTrue()
        assertThat(PersianText.normalizeForSearch("")).isEmpty()
    }

    @Test
    fun origRangeExtendsEndOverTrailingMarksButNotStart() {
        // lam + fatha, then tatweel, then RLM, then alef
        val s = "\u0644\u064E\u0640\u200F\u0627"
        val r = PersianText.normalize(s)
        assertThat(r.text).isEqualTo("\u0644\u0627")
        assertThat(r.origRange(0, 1)).isEqualTo(0..2)
        assertThat(r.origRange(1, 2)).isEqualTo(4..4)
        // leading removed characters are excluded
        val t = PersianText.normalize("\u200F\u064Eab")
        assertThat(t.origRange(0, 1)).isEqualTo(2..2)
    }

    @Test
    fun origRangeDoesNotExtendOverDirectionMarksAtEnd() {
        val r = PersianText.normalize("ab\u200F\u064E")
        assertThat(r.origRange(0, 2)).isEqualTo(0..1)
    }

    @Test
    fun origRangeExtendsOverMarksAtStringEnd() {
        val r = PersianText.normalize("ab\u064E\u0651")
        assertThat(r.origRange(1, 2)).isEqualTo(1..3)
    }

    @Test
    fun idempotent() {
        val s = "\u064A\u0643\u06F1\u200C\u200F\u064E x\u00A0\u066B\u06C0"
        val once = n(s)
        assertThat(n(once)).isEqualTo(once)
    }

    @Test
    fun searchNormalisation() {
        assertThat(PersianText.normalizeForSearch("Hello, WORLD! \u00AB\u0643\u0627\u0631\u00BB\u060C\u061B\u061F\u066A"))
            .isEqualTo("hello  world   \u06A9\u0627\u0631     ")
        assertThat(PersianText.normalizeForSearch("\u00C9A-B")).isEqualTo("\u00C9a b")
        assertThat(PersianText.normalizeForSearch("\u06F1\u066C\u06F2")).isEqualTo("1 2")
    }

    @Test
    fun searchTreatsUnicodePunctuationAsSpace() {
        assertThat(PersianText.normalizeForSearch("a\u2026b\u201Cc\u201Dd\u2019e\u2013f\u2022g\u300Ah"))
            .isEqualTo("a b c d e f g h")
        assertThat(PersianText.normalizeForSearch("a+b=c\$d")).isEqualTo("a b c d")
        assertThat(PersianText.normalizeForSearch("\u0915\u0916")).isEqualTo("\u0915\u0916")
    }

    @Test
    fun randomStringsKeepInvariants() {
        val letters = "a Z0\n\t.,-\u064A\u0649\u0643\u06CC\u06A9\u06C0\u06F3\u0664\u066B\u066C\u200C\u00A0\u202F\u3000"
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
            assertThat(r.text).isEqualTo(n(s))
            assertThat(r.origIndex.size).isEqualTo(r.text.length)
            val kept = HashSet<Int>()
            var prev = -1
            for ((k, v) in r.origIndex.withIndex()) {
                assertThat(v).isGreaterThan(prev)
                assertThat(v).isLessThan(s.length)
                // each normalised char is what its original char maps to
                assertThat(n(s[v].toString())).isEqualTo(r.text[k].toString())
                kept.add(v)
                prev = v
            }
            // every skipped original char is a removed one
            for (i in s.indices) {
                if (i !in kept) assertThat(n(s[i].toString())).isEmpty()
            }
            assertThat(PersianText.normalize(r.text).text).isEqualTo(r.text)
            assertThat(PersianText.normalizeForSearch(r.text)).isEqualTo(PersianText.normalizeForSearch(s))
        }
    }

    @Test
    fun performanceSanity() {
        val s = ("\u0631\u0645\u0632 \u064A\u0643\u0628\u0627\u0631 \u06F1\u06F2\u06F3\u06F4 \u200F" + "abc ").repeat(60).take(1000)
        repeat(2000) { PersianText.normalize(s) }
        val runs = 5000
        val t0 = System.nanoTime()
        repeat(runs) { PersianText.normalize(s) }
        val avgMicros = (System.nanoTime() - t0) / runs / 1000.0
        assertThat(avgMicros).isLessThan(1000.0)
    }
}
