package app.jubudu.domain.calendar

import java.time.LocalDate
import java.time.LocalDateTime

/** How [ShamsiText] renders names and digits. Names are data; the interface language is not involved. */
data class ShamsiFormatOptions(
    /** Persian month names (true) or Latin transliterations (false). */
    val persianNames: Boolean = true,
    /** Persian digits (true) or ASCII digits (false). */
    val persianDigits: Boolean = true,
)

/** Formatting and parsing of Shamsi dates. Pure Kotlin, no resources. */
object ShamsiText {
    val persianMonthNames: List<String> =
        "فروردین اردیبهشت خرداد تیر مرداد شهریور مهر آبان آذر دی بهمن اسفند".split(' ')

    val latinMonthNames: List<String> =
        "Farvardin Ordibehesht Khordad Tir Mordad Shahrivar Mehr Aban Azar Dey Bahman Esfand".split(' ')

    private const val PERSIAN_ZERO = '۰'
    private const val ARABIC_INDIC_ZERO = '٠'

    fun monthName(
        month: Int,
        persian: Boolean = true,
    ): String = (if (persian) persianMonthNames else latinMonthNames)[month - 1]

    /** Replaces ASCII digits with Persian ones. */
    fun toPersianDigits(text: String): String =
        buildString {
            for (c in text) append(if (c in '0'..'9') PERSIAN_ZERO + (c - '0') else c)
        }

    /** Replaces Persian and Arabic-Indic digits with ASCII ones. */
    fun toAsciiDigits(text: String): String =
        buildString {
            for (c in text) {
                append(
                    when (c) {
                        in '۰'..'۹' -> '0' + (c - PERSIAN_ZERO)
                        in '٠'..'٩' -> '0' + (c - ARABIC_INDIC_ZERO)
                        else -> c
                    },
                )
            }
        }

    private fun digits(
        text: String,
        o: ShamsiFormatOptions,
    ) = if (o.persianDigits) toPersianDigits(text) else text

    /** "10 آبان" / "10 Aban". */
    fun dayMonth(
        j: JalaliDate,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ): String = "${digits(j.day.toString(), o)} ${monthName(j.month, o.persianNames)}"

    /** "10 آبان 1405" / "10 Aban 1405". */
    fun dayMonthYear(
        j: JalaliDate,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ): String = "${dayMonth(j, o)} ${digits(j.year.toString(), o)}"

    /** "1405/08/10". */
    fun numeric(
        j: JalaliDate,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ): String {
        val y = j.year.toString().padStart(4, '0')
        val m = j.month.toString().padStart(2, '0')
        val d = j.day.toString().padStart(2, '0')
        return digits("$y/$m/$d", o)
    }

    fun dayMonth(
        d: LocalDate,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ) = dayMonth(Jalali.fromGregorian(d), o)

    fun dayMonthYear(
        d: LocalDate,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ) = dayMonthYear(Jalali.fromGregorian(d), o)

    fun numeric(
        d: LocalDate,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ) = numeric(Jalali.fromGregorian(d), o)

    fun dayMonth(
        d: LocalDateTime,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ) = dayMonth(d.toLocalDate(), o)

    fun dayMonthYear(
        d: LocalDateTime,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ) = dayMonthYear(d.toLocalDate(), o)

    fun numeric(
        d: LocalDateTime,
        o: ShamsiFormatOptions = ShamsiFormatOptions(),
    ) = numeric(d.toLocalDate(), o)

    /**
     * Parses a numeric Shamsi date with separators `/`, `-` or `.` (ASCII or Persian digits). Three fields required.
     *
     * - Year first: `1405/08/10`, `1405/8/1`, and two-digit year `05/08/10`.
     * - Day first when the LAST field has four digits: `10/08/1405`.
     * - Window rule for a two-digit year: it is always read as 14yy (00-99 -> 1400-1499). Persian dates in messages
     *   are current, so the 1400s window covers today; older years must be written with four digits.
     *
     * Returns null for malformed input or an impossible date (such as 31 Mehr or 30 Esfand in a non-leap year).
     */
    fun parseNumeric(text: String): JalaliDate? {
        val parts = toAsciiDigits(text.trim()).split('/', '-', '.')
        if (parts.size != 3 || parts.any { it.isEmpty() || it.length > 4 || !it.all { c -> c in '0'..'9' } }) return null
        val (a, b, c) = parts
        val date =
            when {
                c.length == 4 && a.length <= 2 -> JalaliDate(c.toInt(), b.toInt(), a.toInt())
                a.length == 4 && c.length <= 2 -> JalaliDate(a.toInt(), b.toInt(), c.toInt())
                a.length == 2 && c.length <= 2 -> JalaliDate(1400 + a.toInt(), b.toInt(), c.toInt())
                else -> return null
            }
        return date.takeIf { it.isValid }
    }
}
