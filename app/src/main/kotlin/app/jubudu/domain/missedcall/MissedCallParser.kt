package app.jubudu.domain.missedcall

import app.jubudu.domain.calendar.Jalali
import app.jubudu.domain.calendar.JalaliDate
import app.jubudu.domain.irfinance.IrDate
import app.jubudu.domain.text.PersianText
import java.time.LocalTime

/** One call sentence of a notice. [callerNumber] is as printed (for example `+989000000001`). */
data class MissedCallRecord(
    val callerNumber: String,
    val callTimeMillis: Long,
    val count: Int,
)

/**
 * A parsed operator missed-call notice. [usefulEnd] is an index into the ORIGINAL body: `body[0, usefulEnd)` is the
 * useful part (the call sentences), the rest is the operator's advertisement.
 */
data class MissedCallNotice(
    val calls: List<MissedCallRecord>,
    val usefulEnd: Int,
)

/**
 * Parses operator missed-call notices ("you had N call(s) from NUMBER on DATE TIME", F12). Pure. The patterns are a table
 * ([VARIANTS], one row per operator wording) matched against the normalised text; a variant adds a row, not code.
 * Group order of every pattern: day, month, year (Shamsi), hour, minute, count, number.
 */
object MissedCallParser {
    private const val MAX_BODY = 1000

    /** Irancell: one or more sentences at the very start of the message, then the advertisement. */
    private val IRANCELL =
        Regex(
            """\s*شما در تاریخ\s+(\d{1,2})/(\d{1,2})/(\d{4})\s+(\d{1,2}):(\d{2})""" +
                """\s+تعداد\s+(\d+)\s+تماس از\s+(\+?\d{5,15})\s+داشته\s*[ایي]ید\s*\.?""",
        )

    private val VARIANTS: List<Regex> = listOf(IRANCELL)

    fun parse(body: String): MissedCallNotice? {
        if (body.isEmpty() || body.length > MAX_BODY) return null
        val norm = PersianText.normalize(body)
        for (variant in VARIANTS) {
            val calls = ArrayList<MissedCallRecord>()
            var pos = 0
            while (pos < norm.text.length) {
                val m = variant.matchAt(norm.text, pos) ?: break
                val record = record(m) ?: return null
                calls += record
                pos = m.range.last + 1
            }
            if (calls.isEmpty()) continue
            val end = norm.origRange(pos - 1, pos).last + 1
            return MissedCallNotice(calls, end)
        }
        return null
    }

    private fun record(m: MatchResult): MissedCallRecord? {
        val g = m.groupValues
        val date = JalaliDate(g[3].toInt(), g[2].toInt(), g[1].toInt())
        val hour = g[4].toInt()
        val minute = g[5].toInt()
        if (!date.isValid || hour > 23 || minute > 59) return null
        val millis =
            Jalali
                .toGregorian(date)
                .atTime(LocalTime.of(hour, minute))
                .atZone(IrDate.ZONE)
                .toInstant()
                .toEpochMilli()
        return MissedCallRecord(g[7], millis, g[6].toIntOrNull() ?: return null)
    }
}

/**
 * The one helper every surface calls to show a body that may be a missed-call notice: the useful part is shown
 * normally, the advertisement muted (bubble) or omitted (preview, notification, search snippet).
 */
object MissedCallDisplay {
    class Split(
        val useful: String,
        val muted: String,
    )

    /** Null when [body] is not a missed-call notice. */
    fun split(body: String): Split? {
        val notice = MissedCallParser.parse(body) ?: return null
        return Split(body.substring(0, notice.usefulEnd).trim(), body.substring(notice.usefulEnd).trim())
    }

    /** The text for list previews, notifications and search snippets: the advertisement left out. */
    fun previewText(body: String): String = split(body)?.useful ?: body
}
