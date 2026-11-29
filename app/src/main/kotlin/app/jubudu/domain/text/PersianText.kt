package app.jubudu.domain.text

/**
 * Normaliser for Persian/Arabic SMS text. It is applied to everything that is
 * EVALUATED (rules, code detection, search) and never to stored or displayed
 * text. Patterns are therefore written against normalised text.
 *
 * Contract of [normalize]:
 * - Arabic yeh U+064A and alef maksura U+0649 become Persian yeh U+06CC; Arabic kaf
 *   U+0643 becomes keheh U+06A9. No other letter is folded.
 * - Persian (U+06F0-06F9) and Arabic-Indic (U+0660-0669) digits become ASCII digits;
 *   U+066B becomes '.', U+066C becomes ','.
 * - ZWNJ and every Unicode space separator (no-break space, narrow no-break space,
 *   ideographic space, ...) become one ASCII space each. Runs are not collapsed and
 *   line breaks are untouched.
 * - Direction marks and isolates, ZWJ, ZWSP, word joiner, BOM, soft hyphen, tatweel
 *   and Arabic diacritics are removed.
 * - Nothing else changes: no NFC/NFD, no case folding, no generic digit folding.
 * - The result is idempotent, and every character of the result maps back to its
 *   index in the original through [Normalized.origIndex] (the map is strictly
 *   increasing).
 */
object PersianText {
    /**
     * Result of [normalize]. [origIndex] has one entry per char of [text]: the
     * UTF-16 index of that char in the original string.
     */
    class Normalized(val text: String, val origIndex: IntArray) {
        /**
         * Maps the normalised range [start, endExclusive) to the inclusive range of
         * original indices it covers. An empty input range gives an empty range.
         */
        fun origRange(start: Int, endExclusive: Int): IntRange {
            require(start in 0..endExclusive && endExclusive <= text.length) {
                "range $start..$endExclusive out of bounds for length ${text.length}"
            }
            if (start == endExclusive) return IntRange.EMPTY
            return origIndex[start]..origIndex[endExclusive - 1]
        }
    }

    private const val REMOVE = -1

    /** Returns the replacement char code, [REMOVE], or [c] itself when unchanged. */
    private fun map(c: Char): Int {
        val code = c.code
        if (code < 0xA0) return code
        return when (code) {
            0x00A0, 0x202F, 0x200C -> ' '.code
            0x00AD, 0x061C, 0x0640, 0x0670, 0x200B, 0x200D, 0x200E, 0x200F, 0x2060, 0xFEFF -> REMOVE
            0x0649, 0x064A -> 0x06CC
            0x0643 -> 0x06A9
            0x066B -> '.'.code
            0x066C -> ','.code
            in 0x0660..0x0669 -> '0'.code + (code - 0x0660)
            in 0x06F0..0x06F9 -> '0'.code + (code - 0x06F0)
            in 0x064B..0x065F, in 0x06D6..0x06ED, in 0x202A..0x202E, in 0x2066..0x2069 -> REMOVE
            else -> if (Character.getType(c) == Character.SPACE_SEPARATOR.toInt()) ' '.code else code
        }
    }

    fun normalize(s: String): Normalized {
        val n = s.length
        var i = 0
        while (i < n && map(s[i]) == s[i].code) i++
        if (i == n) return Normalized(s, IntArray(n) { it })
        val sb = StringBuilder(n)
        val idx = IntArray(n)
        sb.append(s, 0, i)
        for (k in 0 until i) idx[k] = k
        var len = i
        while (i < n) {
            val m = map(s[i])
            if (m != REMOVE) {
                sb.append(m.toChar())
                idx[len++] = i
            }
            i++
        }
        return Normalized(sb.toString(), idx.copyOf(len))
    }

    fun normalizeText(s: String): String = normalize(s).text

    private const val SEARCH_PUNCTUATION = "،؛؟«»٪" +
        "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

    /**
     * [normalize] followed by turning Arabic/Persian and ASCII punctuation into
     * spaces and lower-casing ASCII letters only.
     */
    fun normalizeForSearch(s: String): String {
        val t = normalize(s).text
        val sb = StringBuilder(t.length)
        for (c in t) {
            sb.append(
                when {
                    c in 'A'..'Z' -> c + 32
                    SEARCH_PUNCTUATION.indexOf(c) >= 0 -> ' '
                    else -> c
                },
            )
        }
        return sb.toString()
    }
}

fun normalize(s: String): PersianText.Normalized = PersianText.normalize(s)

fun normalizeText(s: String): String = PersianText.normalizeText(s)

fun normalizeForSearch(s: String): String = PersianText.normalizeForSearch(s)
