package app.jubudu.ui.common

import androidx.compose.runtime.staticCompositionLocalOf
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.calendar.Jalali
import app.jubudu.domain.calendar.ShamsiText
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * The ONE place a calendar DATE is formatted for the user (F13), next to [ClockFormat] for clocks. Every date surface
 * (inbox rows, conversation separators, metadata line, details dialog, alerts, finance headers, notifications) goes
 * through here with the user's [CalendarStyle]; `AppCalendarContractTest` fails the build if a date pattern or the
 * legacy platform date formatter shows up elsewhere in `ui/` or `notification/`.
 *
 * Gregorian output uses the display locale's month names; Shamsi output uses the names and digits chosen in
 * [CalendarStyle] (names are data, the interface language is not involved).
 *
 * A [YearMonth] passed with a Shamsi style is read as a JALALI year and month (see [monthOf]); with a Gregorian style
 * it is an ordinary Gregorian month. Callers get one from [monthOf] with the same style they format with.
 */
object AppCalendar {
    // Patterns only; the locale is applied per call because formatters freeze the locale they were built with.
    private val weekdayFormat = DateTimeFormatter.ofPattern("EEE")
    private val dayMonthFormat = DateTimeFormatter.ofPattern("d MMM")
    private val dayMonthYearFormat = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val fullDateFormat = DateTimeFormatter.ofPattern("d MMMM yyyy")
    private val monthYearFormat = DateTimeFormatter.ofPattern("MMMM yyyy")
    private val monthFormat = DateTimeFormatter.ofPattern("MMM")

    /** U+2068 FIRST STRONG ISOLATE: the text inside takes the direction of its first strong letter. */
    const val FSI = '\u2068'

    /** U+2069 POP DIRECTIONAL ISOLATE: closes [FSI]. */
    const val PDI = '\u2069'

    /**
     * Wraps a Shamsi date that contains Persian letters in a first-strong isolate. Without it the bidi algorithm
     * reorders the date inside English text ("Due 8 Azar" with Persian script comes out as day, year, month) and
     * pulls a following clock time into the date's run. The isolate's direction comes from the month name (the
     * first strong letter, digits are neutral), so the date reads right to left as a Persian reader expects, as one
     * unit, and the surrounding English keeps its own order. Latin month names need no mark.
     */
    internal fun isolate(
        text: String,
        style: CalendarStyle,
    ): String = if (style.isShamsi && style.shamsiOptions.persianNames) "$FSI$text$PDI" else text

    /** Weekday name ("Tue"); calendar-neutral, so no style. */
    fun weekday(
        date: TemporalAccessor,
        locale: Locale,
    ): String = weekdayFormat.withLocale(locale).format(date)

    /** "12 Mar" / "10 Aban". */
    fun dayMonth(
        date: LocalDate,
        style: CalendarStyle,
        locale: Locale,
    ): String =
        if (style.isShamsi) {
            isolate(ShamsiText.dayMonth(date, style.shamsiOptions), style)
        } else {
            dayMonthFormat.withLocale(locale).format(date)
        }

    /** "12 Mar 2026" / "10 Aban 1405". */
    fun dayMonthYear(
        date: LocalDate,
        style: CalendarStyle,
        locale: Locale,
    ): String =
        if (style.isShamsi) {
            isolate(ShamsiText.dayMonthYear(date, style.shamsiOptions), style)
        } else {
            dayMonthYearFormat.withLocale(locale).format(date)
        }

    /** "12 March 2026" / "10 Aban 1405" (Shamsi names are already full). */
    fun fullDate(
        date: LocalDate,
        style: CalendarStyle,
        locale: Locale,
    ): String =
        if (style.isShamsi) {
            isolate(ShamsiText.dayMonthYear(date, style.shamsiOptions), style)
        } else {
            fullDateFormat.withLocale(locale).format(date)
        }

    /** "March 2026" / "Aban 1405" for a month made by [monthOf] with the same [style]. */
    fun monthYear(
        month: YearMonth,
        style: CalendarStyle,
        locale: Locale,
    ): String =
        if (style.isShamsi) {
            val o = style.shamsiOptions
            val year = month.year.toString().let { if (o.persianDigits) ShamsiText.toPersianDigits(it) else it }
            isolate("${ShamsiText.monthName(month.monthValue, o.persianNames)} $year", style)
        } else {
            monthYearFormat.withLocale(locale).format(month.atDay(1))
        }

    /** "Mar" / "Aban": the short month name for a month made by [monthOf] with the same [style]. */
    fun monthShort(
        month: YearMonth,
        style: CalendarStyle,
        locale: Locale,
    ): String =
        if (style.isShamsi) {
            isolate(ShamsiText.monthName(month.monthValue, style.shamsiOptions.persianNames), style)
        } else {
            monthFormat.withLocale(locale).format(month.atDay(1))
        }

    /** The month bucket of [date] in the calendar of [style]: Gregorian, or the Jalali year and month for Shamsi. */
    fun monthOf(
        date: LocalDate,
        style: CalendarStyle,
    ): YearMonth =
        if (style.isShamsi) {
            Jalali.fromGregorian(date).let { YearMonth.of(it.year, it.month) }
        } else {
            YearMonth.from(date)
        }

    /** True when [a] and [b] fall in the same year of the calendar of [style]. */
    fun sameYear(
        a: LocalDate,
        b: LocalDate,
        style: CalendarStyle,
    ): Boolean = monthOf(a, style).year == monthOf(b, style).year

    /** The other calendar: what a tap on a message time switches to. */
    fun toggled(system: CalendarSystem): CalendarSystem =
        when (system) {
            CalendarSystem.GREGORIAN -> CalendarSystem.SHAMSI
            CalendarSystem.SHAMSI -> CalendarSystem.GREGORIAN
        }
}

/** The user's [CalendarStyle], provided once at the app root so every date surface follows the same choice. */
val LocalCalendarStyle = staticCompositionLocalOf { CalendarStyle() }
