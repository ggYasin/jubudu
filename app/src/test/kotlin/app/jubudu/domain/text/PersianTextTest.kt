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
    fun hehWithYehAboveFoldsLikeItsDecomposedSpelling() {
        assertThat(n("ۀ")).isEqualTo("ه")
        assertThat(n("هٔ")).isEqualTo("ه")
        assertThat(n("خانۀ")).isEqualTo(n("خانهٔ"))
    }

    @Test
    fun otherLettersUntouched() {
        val s = "هیکاآةأإؤئءہەٱژپ"
        assertThat(n(s)).isEqualTo(s)
    }

    @Test
    fun softHyphenInsidePersianWordIsRemoved() {
        val r = PersianText.normalize("بان­ک")
        assertThat(r.text).isEqualTo("بانک")
        assertThat(r.origIndex.toList()).containsExactly(0, 1, 2, 4).inOrder()
    }

    @Test
    fun persianDigitsFold() {
        assertThat(n("۰۱۲۳۴۵۶۷۸۹")).isEqualTo("0123456789")
    }

    @Test
    fun arabicIndicDigitsAndSeparatorsFold() {
        assertThat(n("٠١٢٣٤٥٦٧٨٩")).isEqualTo("0123456789")
        assertThat(n("١٬٢٣٤٫٥")).isEqualTo("1,234.5")
    }

    @Test
    fun eachSpaceSeparatorBecomesOneAsciiSpace() {
        val spaces = listOf("‌", " ", " ", " ", " ", " ", " ", " ", "　")
        for (sp in spaces) {
            assertThat(n("a${sp}b")).isEqualTo("a b")
        }
    }

    @Test
    fun spaceRunsAreNotCollapsed() {
        assertThat(n("a  ‌b")).isEqualTo("a   b")
    }

    @Test
    fun lineBreaksAndTabsStay() {
        assertThat(n("a\nb\r\nc\td")).isEqualTo("a\nb\r\nc\td")
        assertThat(n("a b c\u0085d")).isEqualTo("a b c\u0085d")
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
        val s = "कख१ Tiếng Việt 😀 ❤️ café é １ 1⃣ ABC"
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
        assertThat(r.origRange(2, 3)).isEqualTo(3..3)
    }

    @Test
    fun removalsAtStartEndAndInRuns() {
        assertThat(PersianText.normalize("‏‏ab").origIndex.toList()).containsExactly(2, 3).inOrder()
        assertThat(PersianText.normalize("ab‏‏").origIndex.toList()).containsExactly(0, 1).inOrder()
        assertThat(PersianText.normalize("a‏َ­b").origIndex.toList()).containsExactly(0, 4).inOrder()
        val onlyRemoved = PersianText.normalize("‏َ")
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
        val s = "لَـ‏ا"
        val r = PersianText.normalize(s)
        assertThat(r.text).isEqualTo("لا")
        assertThat(r.origRange(0, 1)).isEqualTo(0..2)
        assertThat(r.origRange(1, 2)).isEqualTo(4..4)
        // leading removed characters are excluded
        val t = PersianText.normalize("‏َab")
        assertThat(t.origRange(0, 1)).isEqualTo(2..2)
    }

    @Test
    fun origRangeDoesNotExtendOverDirectionMarksAtEnd() {
        val r = PersianText.normalize("ab‏َ")
        assertThat(r.origRange(0, 2)).isEqualTo(0..1)
    }

    @Test
    fun origRangeExtendsOverMarksAtStringEnd() {
        val r = PersianText.normalize("abَّ")
        assertThat(r.origRange(1, 2)).isEqualTo(1..3)
    }

    @Test
    fun idempotent() {
        val s = "يك۱‌‏َ x ٫ۀ"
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
    fun searchTreatsUnicodePunctuationAsSpace() {
        assertThat(PersianText.normalizeForSearch("a…b“c”d’e–f•g《h"))
            .isEqualTo("a b c d e f g h")
        assertThat(PersianText.normalizeForSearch("a+b=c\$d")).isEqualTo("a b c d")
        assertThat(PersianText.normalizeForSearch("कख")).isEqualTo("कख")
    }

    @Test
    fun randomStringsKeepInvariants() {
        val letters = "a Z0\n\t.,-يىكیکۀ۳٤٫٬‌  　"
        val invisible = "‎‏‪‮⁦⁩؜‍​⁠﻿­ـ"
        val marks = "ًٰٟۭۖابकệ😀"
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
        val s = ("رمز يكبار ۱۲۳۴ ‏" + "abc ").repeat(60).take(1000)
        repeat(2000) { PersianText.normalize(s) }
        val runs = 5000
        val t0 = System.nanoTime()
        repeat(runs) { PersianText.normalize(s) }
        val avgMicros = (System.nanoTime() - t0) / runs / 1000.0
        assertThat(avgMicros).isLessThan(1000.0)
    }
}
