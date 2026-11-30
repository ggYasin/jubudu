package app.jubudu.domain.irfinance

import app.jubudu.domain.calendar.Jalali
import app.jubudu.domain.calendar.JalaliDate
import app.jubudu.domain.calendar.ShamsiText
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/** Where the instant of an Iranian finance message came from. */
enum class TimeSource {
    /** Date and time written in the message body. */
    BODY,

    /** Only a date was written: 00:00:00 of that day. */
    DATE_ONLY,

    /** The body gave nothing usable: the receive time. */
    RECEIVED,
}

/** The instant a finance message happened, and how it was found. */
data class IrInstant(
    val epochMillis: Long,
    val source: TimeSource,
)

/** The shapes of the date part of a bank message (finance-port-spec 2.8). */
enum class IrDateFormat {
    /** Year-month-day or day-month-year, 4- or 2-digit year (`1400/01/02`, `00/01/02`, `02/01/1400`). */
    DATE,

    /** `MM/DD`, no year. */
    MONTH_DAY,

    /** `MMDD`, no year, no separator. */
    MMDD,
}

/**
 * Turns the date and time a bank printed into an instant. Banks print Tehran wall-clock time, also when the phone is
 * abroad, so everything here is in `Asia/Tehran` with its historical daylight saving (observed until 2022), never in
 * the device zone. Pure functions.
 */
object IrDate {
    val ZONE: ZoneId = ZoneId.of("Asia/Tehran")

    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_DRIFT_MS = 2 * DAY_MS

    /**
     * `dateText` null means a time-only message (Pasargad dynamic passwords): the candidate days are the receive day and
     * the days either side of it. `timeText` null means date only (00:00:00, [TimeSource.DATE_ONLY]). Whatever cannot be
     * resolved, or lies more than two days from [receivedAt], gives [receivedAt] with [TimeSource.RECEIVED].
     */
    fun resolve(
        dateText: String?,
        timeText: String?,
        format: IrDateFormat,
        receivedAt: Long,
    ): IrInstant {
        val received = IrInstant(receivedAt, TimeSource.RECEIVED)
        if (dateText == null && timeText == null) return received
        val time = if (timeText == null) LOCAL_MIDNIGHT else parseTime(timeText) ?: return received
        val receivedDay = Instant.ofEpochMilli(receivedAt).atZone(ZONE).toLocalDate()
        val days =
            if (dateText == null) {
                listOf(receivedDay.minusDays(1), receivedDay, receivedDay.plusDays(1))
            } else {
                candidateDays(dateText, format, Jalali.fromGregorian(receivedDay).year)
            }
        val chosen =
            days
                .map { toInstant(it, time, receivedAt) }
                .filter { it <= receivedAt + DAY_MS }
                .minByOrNull { abs(it - receivedAt) }
                ?: return received
        if (abs(chosen - receivedAt) > MAX_DRIFT_MS) return received
        return IrInstant(chosen, if (timeText == null) TimeSource.DATE_ONLY else TimeSource.BODY)
    }

    private val LOCAL_MIDNIGHT = Triple(0, 0, 0)

    /** `H:MM` or `H:MM:SS`, 24-hour; null when malformed or out of range. */
    private fun parseTime(text: String): Triple<Int, Int, Int>? {
        val parts = ShamsiText.toAsciiDigits(text.trim()).split(':')
        if (parts.size !in 2..3 || parts.any { it.isEmpty() || it.length > 2 || !it.all { c -> c in '0'..'9' } }) return null
        val h = parts[0].toInt()
        val m = parts[1].toInt()
        val s = if (parts.size == 3) parts[2].toInt() else 0
        if (h > 23 || m > 59 || s > 59) return null
        return Triple(h, m, s)
    }

    private fun candidateDays(
        text: String,
        format: IrDateFormat,
        referenceYear: Int,
    ): List<LocalDate> =
        when (format) {
            IrDateFormat.DATE -> {
                listOfNotNull(ShamsiText.parseNumeric(text, referenceYear)?.let { Jalali.toGregorian(it) })
            }

            IrDateFormat.MONTH_DAY -> {
                val parts = ShamsiText.toAsciiDigits(text.trim()).split('/')
                if (parts.size == 2 && parts.all { it.length in 1..2 && it.all { c -> c in '0'..'9' } }) {
                    withYears(parts[0].toInt(), parts[1].toInt(), referenceYear)
                } else {
                    emptyList()
                }
            }

            IrDateFormat.MMDD -> {
                val digits = ShamsiText.toAsciiDigits(text.trim())
                if (digits.length == 4 && digits.all { it in '0'..'9' }) {
                    withYears(digits.take(2).toInt(), digits.drop(2).toInt(), referenceYear)
                } else {
                    emptyList()
                }
            }
        }

    /** The valid dates of month and day in the years around the reference year. */
    private fun withYears(
        month: Int,
        day: Int,
        referenceYear: Int,
    ): List<LocalDate> =
        (referenceYear - 1..referenceYear + 1)
            .map { JalaliDate(it, month, day) }
            .filter { it.isValid }
            .map { Jalali.toGregorian(it) }

    /**
     * The instant of Tehran wall-clock [time] on [day]. In the repeated autumn hour the offset whose instant is nearest
     * to [receivedAt] wins; a wall time inside the spring gap moves forward by the gap (the default of `atZone`).
     */
    private fun toInstant(
        day: LocalDate,
        time: Triple<Int, Int, Int>,
        receivedAt: Long,
    ): Long {
        val local = LocalDateTime.of(day, java.time.LocalTime.of(time.first, time.second, time.third))
        val offsets = ZONE.rules.getValidOffsets(local)
        if (offsets.isEmpty()) return local.atZone(ZONE).toInstant().toEpochMilli()
        return offsets.map { local.toInstant(it).toEpochMilli() }.minBy { abs(it - receivedAt) }
    }
}
