package app.jubudu.domain.iranrules

import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.text.PersianText

/**
 * Rule text (rules-port-spec 2.1): the form of a message body the Iranian pack's phrases are
 * matched against. It is [PersianText.normalizeText] followed by [fold], a rule-only 1:1
 * substitution that is NOT part of [PersianText] (whose contract search also uses).
 *
 * Both steps are 1:1 or removals, so `PersianText.normalize(body).origIndex` still maps rule-text
 * offsets back to the original text (for highlighting).
 */
object RuleText {
    /** The evaluation cap shared with the categoriser. */
    const val MAX_LENGTH = MessageCategorizer.MAX_EVAL_BODY_LENGTH

    /** The rule text of [body]: first [MAX_LENGTH] chars, normalised, then folded. */
    fun of(body: String): String = fold(PersianText.normalizeText(body.take(MAX_LENGTH)))

    /**
     * The rule-only fold: U+0623, U+0625, U+0671 to U+0627 (alef); U+0629 (teh marbuta) to
     * U+0647 (heh); U+066A (Arabic percent) to '%'; CR, U+2028, U+2029 to LF.
     */
    fun fold(s: String): String {
        var first = 0
        while (first < s.length && foldChar(s[first]) == s[first]) first++
        if (first == s.length) return s
        val sb = StringBuilder(s.length)
        sb.append(s, 0, first)
        for (i in first until s.length) sb.append(foldChar(s[i]))
        return sb.toString()
    }

    private fun foldChar(c: Char): Char =
        when (c.code) {
            0x0623, 0x0625, 0x0671 -> 'ا'
            0x0629 -> 'ه'
            0x066A -> '%'
            0x000D, 0x2028, 0x2029 -> '\n'
            else -> c
        }
}
