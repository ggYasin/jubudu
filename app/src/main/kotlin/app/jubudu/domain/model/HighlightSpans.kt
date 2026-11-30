package app.jubudu.domain.model

/**
 * Finds the character ranges of a message that the "highlight amounts and
 * codes" view option shows in bold: written amounts (a number glued to a
 * currency word or symbol, ASCII or Persian digits) and the message's
 * already-detected verification code. Nothing else is ever bolded: a bare
 * number (phone number, date, card fragment) has no currency next to it and
 * is not an amount.
 */
object HighlightSpans {
    private const val D = "0-9\\u06F0-\\u06F9\\u0660-\\u0669"
    private const val NUM = "[$D](?:[$D,\\u066C\\u066B.\\u060C]*[$D])?"
    private const val WORD_AFTER =
        "(?:\\s{0,2})(?:\\u0631\\u06CC\\u0627\\u0644|\\u062A\\u0648\\u0645\\u0627\\u0646|\\u062F\\u0644\\u0627\\u0631|" +
            "(?i:rials?|tomans?|toman|irr|irt|usd|eur|inr|gbp|dollars?|euros?|rs\\.?)(?![A-Za-z]))"
    private const val SYMBOL_BEFORE = "(?:[\\$\\u20AC\\u00A3\\u20B9]|(?i:rs\\.?|usd|eur|inr|gbp)(?![A-Za-z]))\\s?"
    private val after = Regex("(?<![$D.,])$NUM$WORD_AFTER")
    private val before = Regex("$SYMBOL_BEFORE$NUM(?![$D])")

    /** Sorted, non-overlapping ranges (start inclusive, end exclusive). */
    fun find(
        body: String,
        code: String? = null,
    ): List<IntRange> {
        val found = mutableListOf<IntRange>()
        for (m in after.findAll(body)) found += m.range.first until m.range.last + 1
        for (m in before.findAll(body)) found += m.range.first until m.range.last + 1
        val codeRange = if (code.isNullOrBlank()) null else findCode(body, code)
        if (codeRange != null && found.none { it.first <= codeRange.last && codeRange.first <= it.last }) found += codeRange
        return merge(found)
    }

    private fun digits(s: String): String =
        buildString(s.length) {
            for (c in s) {
                append(
                    when (c) {
                        in '۰'..'۹' -> '0' + (c - '۰')
                        in '٠'..'٩' -> '0' + (c - '٠')
                        else -> c
                    },
                )
            }
        }

    private fun findCode(
        body: String,
        code: String,
    ): IntRange? {
        val norm = digits(body)
        val target = digits(code)
        var from = 0
        while (true) {
            val at = norm.indexOf(target, from)
            if (at < 0) return null
            val end = at + target.length
            if (!glued(norm, at - 1, -1) && !glued(norm, end, 1)) return at until end
            from = at + 1
        }
    }

    /** True when the character at [i] (next to a candidate code, [dir] away from it) glues it to a longer token. */
    private fun glued(
        text: String,
        i: Int,
        dir: Int,
    ): Boolean {
        val c = text.getOrNull(i) ?: return false
        if (c.isLetterOrDigit()) return true
        return c == '.' && text.getOrNull(i + dir)?.isDigit() == true
    }

    private fun merge(ranges: List<IntRange>): List<IntRange> {
        val out = mutableListOf<IntRange>()
        for (r in ranges.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last + 1) {
                out[out.size - 1] = last.first..maxOf(last.last, r.last)
            } else {
                out += r
            }
        }
        return out
    }
}
