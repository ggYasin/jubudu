package app.jubudu.domain.irfinance

import app.jubudu.domain.iranrules.RuleText
import app.jubudu.domain.text.PersianText

/**
 * Maps a span read from the NORMALISED finance text back to the body the sender wrote, so a merchant name keeps its
 * own spelling (Arabic or Persian letters, digits, half-spaces). The normalisation is 1:1 or removal, so the offset map of
 * [PersianText.normalize] covers it; the finance text's extra step (runs of spaces collapsed) is matched with a flexible gap.
 */
object OriginalSpelling {
    /** The original-body text of [span], or [span] itself when it cannot be located. */
    fun of(
        body: String,
        span: String,
        max: Int = 40,
    ): String {
        val words = span.trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return span
        val normalized = PersianText.normalize(body.take(RuleText.MAX_LENGTH))
        val ruleText = RuleText.fold(normalized.text)
        val pattern = words.joinToString("[ \t]+") { Regex.escape(it) }
        val m = Regex(pattern).find(ruleText) ?: return span
        val range = normalized.origRange(m.range.first, m.range.last + 1)
        return body.substring(range.first, range.last + 1).trim().take(max)
    }
}
