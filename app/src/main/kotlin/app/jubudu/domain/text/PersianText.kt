package app.jubudu.domain.text

/**
 * Normaliser for Persian/Arabic SMS text. It is applied to everything that is
 * EVALUATED (rules, code detection, search) and never to stored or displayed
 * text. Patterns are therefore written against normalised text.
 *
 * Contract of [normalize] (exact code points):
 * - Folded letters: U+064A (Arabic yeh) and U+0649 (alef maksura) become U+06CC
 *   (Persian yeh); U+0643 (Arabic kaf) becomes U+06A9 (keheh); U+06C0 (heh with yeh
 *   above) becomes U+0647 (heh), the same result as its decomposed spelling
 *   U+0647 U+0654. No other letter is folded; in particular hamza forms
 *   (U+0621-0626, U+0671), teh marbuta U+0629, U+06C1 and U+06D5 are kept.
 * - Digits: U+06F0-06F9 and U+0660-0669 become ASCII 0-9; U+066B becomes '.';
 *   U+066C becomes ','.
 * - Spaces: U+200C (ZWNJ) and every char whose [Character.getType] is
 *   SPACE_SEPARATOR (U+00A0, U+1680, U+2000-200A, U+202F, U+205F, U+3000) become one
 *   ASCII space each. Runs are not collapsed; line breaks, tabs, U+2028 and U+2029
 *   are untouched. Consequence for patterns: a half-space inside a compound word (for
 *   example the "mi-" verb prefix) appears as an ASCII space, so patterns should
 *   allow an optional space there.
 * - Removed: U+00AD, U+061C, U+0640, U+064B-065F, U+0670, U+06D6-06ED, U+200B,
 *   U+200D, U+200E, U+200F, U+202A-202E, U+2060, U+2066-2069, U+FEFF.
 * - Nothing else changes: no NFC/NFD, no case folding, no generic digit folding.
 * - Idempotent. Every char of the result maps back to its index in the original
 *   through [Normalized.origIndex] (strictly increasing).
 */
object PersianText {
    /**
     * Result of [normalize]. [origIndex] has one entry per char of [text]: the
     * UTF-16 index of that char in the original string. For unchanged input the
     * identity map is created only when first requested.
     */
    class Normalized internal constructor(
        val text: String,
        private val original: String,
        private val map: IntArray?,
    ) {
        val origIndex: IntArray by lazy(LazyThreadSafetyMode.NONE) {
            map ?: IntArray(text.length) { it }
        }

        /**
         * Maps the normalised range [start, endExclusive) to the INCLUSIVE range of
         * original indices it covers (use `last + 1` as an exclusive end for spans).
         * An empty input range gives an empty range.
         *
         * Edges: removed characters before the first kept character are excluded;
         * removed characters inside the range are included; after the last kept
         * character the range is extended over directly following combining marks
         * and tatweel (U+064B-065F, U+0670, U+06D6-06ED, U+0640) because they belong
         * to that letter, but never over direction marks or other removed characters.
         * The start is never extended.
         */
        fun origRange(
            start: Int,
            endExclusive: Int,
        ): IntRange {
            require(start in 0..endExclusive && endExclusive <= text.length) {
                "range $start..$endExclusive out of bounds for length ${text.length}"
            }
            if (start == endExclusive) return IntRange.EMPTY
            val index = origIndex
            var last = index[endExclusive - 1]
            val limit = if (endExclusive < text.length) index[endExclusive] else original.length
            while (last + 1 < limit && isAttachedMark(original[last + 1])) last++
            return index[start]..last
        }
    }

    private const val REMOVE = -1

    private fun isAttachedMark(c: Char): Boolean {
        val code = c.code
        return code in 0x064B..0x065F || code == 0x0670 || code in 0x06D6..0x06ED || code == 0x0640
    }

    /** Returns the replacement char code, [REMOVE], or [c] itself when unchanged. */
    private fun map(c: Char): Int {
        val code = c.code
        if (code < 0xA0) return code
        return when (code) {
            0x00A0, 0x202F, 0x200C -> ' '.code
            0x00AD, 0x061C, 0x0640, 0x0670, 0x200B, 0x200D, 0x200E, 0x200F, 0x2060, 0xFEFF -> REMOVE
            0x0649, 0x064A -> 0x06CC
            0x0643 -> 0x06A9
            0x06C0 -> 0x0647
            0x066B -> '.'.code
            0x066C -> ','.code
            in 0x0660..0x0669 -> '0'.code + (code - 0x0660)
            in 0x06F0..0x06F9 -> '0'.code + (code - 0x06F0)
            in 0x064B..0x065F, in 0x06D6..0x06ED, in 0x202A..0x202E, in 0x2066..0x2069 -> REMOVE
            else -> if (Character.getType(c) == Character.SPACE_SEPARATOR.toInt()) ' '.code else code
        }
    }

    /** Index of the first affected char, or s.length when nothing changes. */
    private fun firstAffected(s: String): Int {
        var i = 0
        while (i < s.length && map(s[i]) == s[i].code) i++
        return i
    }

    fun normalize(s: String): Normalized {
        val n = s.length
        val first = firstAffected(s)
        if (first == n) return Normalized(s, s, null)
        val sb = StringBuilder(n)
        val idx = IntArray(n)
        sb.append(s, 0, first)
        for (k in 0 until first) idx[k] = k
        var len = first
        for (i in first until n) {
            val m = map(s[i])
            if (m != REMOVE) {
                sb.append(m.toChar())
                idx[len++] = i
            }
        }
        return Normalized(sb.toString(), s, if (len == n) idx else idx.copyOf(len))
    }

    /** Like [normalize] but without building an offset map. */
    fun normalizeText(s: String): String {
        val first = firstAffected(s)
        if (first == s.length) return s
        val sb = StringBuilder(s.length)
        sb.append(s, 0, first)
        for (i in first until s.length) {
            val m = map(s[i])
            if (m != REMOVE) sb.append(m.toChar())
        }
        return sb.toString()
    }

    private const val ASCII_PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

    private val punctuationTypes =
        setOf(
            Character.CONNECTOR_PUNCTUATION,
            Character.DASH_PUNCTUATION,
            Character.START_PUNCTUATION,
            Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION,
            Character.FINAL_QUOTE_PUNCTUATION,
            Character.OTHER_PUNCTUATION,
        ).map { it.toInt() }.toSet()

    private fun isSearchSeparator(c: Char): Boolean =
        Character.getType(c) in punctuationTypes || ASCII_PUNCTUATION.indexOf(c) >= 0

    /**
     * [normalizeText] followed by turning ALL Unicode punctuation (general categories
     * P*, including the Arabic comma, semicolon, question mark, percent sign,
     * guillemets, curly quotes, ellipsis) and the ASCII punctuation/symbols into
     * spaces, and lower-casing ASCII letters only.
     *
     * It returns no offset map. Every step after normalisation is a 1:1 char
     * substitution, so `normalize(s).origIndex` is also valid for this result when a
     * caller needs offsets.
     */
    fun normalizeForSearch(s: String): String {
        val t = normalizeText(s)
        val sb = StringBuilder(t.length)
        for (c in t) {
            sb.append(
                when {
                    c in 'A'..'Z' -> c + 32
                    isSearchSeparator(c) -> ' '
                    else -> c
                },
            )
        }
        return sb.toString()
    }
}
