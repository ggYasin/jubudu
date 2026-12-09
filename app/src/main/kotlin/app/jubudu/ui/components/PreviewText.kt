package app.jubudu.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString

/**
 * Message text as a list-row PREVIEW (inbox, archive, bin, search): one
 * flowing paragraph instead of the message's own line layout.
 *
 * A multi-line SMS ("Your code:\n12345\nDo not share") used to spend its
 * one or two preview lines on its first short line(s), so the row showed
 * "Your code:" and little else. [flatten] turns every run of whitespace -
 * line and paragraph separators, tabs, the CR of CRLF - into ONE space and
 * trims the ends, so the preview reads the contents end to end and the
 * row's `maxLines` + ellipsis decide where it stops.
 *
 * The paragraph's direction still comes from its own first strong
 * character ([MessageTextDirection.style]), so the whole text is NOT
 * wrapped in an isolate (that would hide the character and fall back to the
 * layout direction). Only [isolateNumberGroups] wraps the digit groups the
 * bidi algorithm would otherwise reorder.
 */
object PreviewText {
    private const val D = "0-9\\u06F0-\\u06F9\\u0660-\\u0669"
    private val whitespaceRun = Regex("[\\s\\u0085\\u2028\\u2029]+")

    /**
     * Digit groups joined by single spaces: card numbers, phone numbers,
     * spaced amounts and codes. Inside a right-to-left paragraph the bidi
     * algorithm treats each group as its own number and lays the groups out
     * right to left ("6037 9918" shows as "9918 6037"). Dates and times
     * (`1403/09/18 12:30`) are left alone: their parts read in Persian order.
     */
    private val numberGroups = Regex("(?<![$D/.,:\\-])\\+?[$D]+(?: [$D]+)+(?![$D/.,:])")

    private const val LRI = '\u2066'
    private const val PDI = '\u2069'

    fun flatten(body: String): String = body.replace(whitespaceRun, " ").trim()

    /** Ranges of [text] that [isolateNumberGroups] wraps left-to-right. */
    fun numberGroupRanges(text: String): List<IntRange> = numberGroups.findAll(text).map { it.range }.toList()

    /**
     * [text] with each [numberGroupRanges] range wrapped in a left-to-right
     * isolate (LRI ... PDI, what `BidiFormatter.unicodeWrap` emits), keeping
     * every span. Run AFTER the bold highlight is computed: the highlight
     * patterns match the plain text and its ranges index into it.
     */
    fun isolateNumberGroups(text: AnnotatedString): AnnotatedString {
        val ranges = numberGroupRanges(text.text)
        if (ranges.isEmpty()) return text
        return buildAnnotatedString {
            var at = 0
            for (r in ranges) {
                append(text.subSequence(at, r.first))
                append(LRI)
                append(text.subSequence(r.first, r.last + 1))
                append(PDI)
                at = r.last + 1
            }
            append(text.subSequence(at, text.length))
        }
    }

    /** The full preview pipeline for a plain (unhighlighted) body. */
    fun of(body: String): AnnotatedString = isolateNumberGroups(AnnotatedString(flatten(body)))
}
