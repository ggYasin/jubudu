package app.jubudu.ui.common

import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.calendar.ShamsiDigits
import app.jubudu.domain.calendar.ShamsiMonthNames
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

class AppCalendarTest {
    private val gregorian = CalendarStyle()
    private val shamsi = CalendarStyle(CalendarSystem.SHAMSI)
    private val shamsiFa = CalendarStyle(CalendarSystem.SHAMSI, ShamsiMonthNames.PERSIAN, ShamsiDigits.PERSIAN)
    private val en = Locale.ENGLISH

    @Test
    fun `gregorian forms use the display locale`() {
        val d = LocalDate.of(2026, 3, 12)
        assertThat(AppCalendar.dayMonth(d, gregorian, en)).isEqualTo("12 Mar")
        assertThat(AppCalendar.dayMonthYear(d, gregorian, en)).isEqualTo("12 Mar 2026")
        assertThat(AppCalendar.fullDate(d, gregorian, en)).isEqualTo("12 March 2026")
        assertThat(AppCalendar.monthYear(YearMonth.of(2026, 3), gregorian, en)).isEqualTo("March 2026")
        assertThat(AppCalendar.monthShort(YearMonth.of(2026, 3), gregorian, en)).isEqualTo("Mar")
        assertThat(AppCalendar.weekday(d, en)).isEqualTo("Thu")
    }

    @Test
    fun `shamsi forms use latin names and ascii digits by default`() {
        val d = LocalDate.of(2024, 3, 20) // 1 Farvardin 1403
        assertThat(AppCalendar.dayMonth(d, shamsi, en)).isEqualTo("1 Farvardin")
        assertThat(AppCalendar.dayMonthYear(d, shamsi, en)).isEqualTo("1 Farvardin 1403")
        assertThat(AppCalendar.fullDate(d, shamsi, en)).isEqualTo("1 Farvardin 1403")
    }

    @Test
    fun `shamsi forms honour persian names and digits`() {
        val d = LocalDate.of(2024, 3, 20)
        assertThat(AppCalendar.dayMonthYear(d, shamsiFa, en)).isEqualTo("۱ فروردین ۱۴۰۳")
        assertThat(AppCalendar.monthYear(AppCalendar.monthOf(d, shamsiFa), shamsiFa, en)).isEqualTo("فروردین ۱۴۰۳")
        val mixed = CalendarStyle(CalendarSystem.SHAMSI, ShamsiMonthNames.PERSIAN, ShamsiDigits.ASCII)
        assertThat(AppCalendar.dayMonthYear(d, mixed, en)).isEqualTo("1 فروردین 1403")
    }

    @Test
    fun `year boundary - Esfand 29 and 30 and 1 Farvardin`() {
        // 1402 is not a leap year (29 Esfand), 1403 is (30 Esfand).
        assertThat(AppCalendar.dayMonthYear(LocalDate.of(2024, 3, 19), shamsi, en)).isEqualTo("29 Esfand 1402")
        assertThat(AppCalendar.dayMonthYear(LocalDate.of(2024, 3, 20), shamsi, en)).isEqualTo("1 Farvardin 1403")
        assertThat(AppCalendar.dayMonthYear(LocalDate.of(2025, 3, 20), shamsi, en)).isEqualTo("30 Esfand 1403")
        assertThat(AppCalendar.dayMonthYear(LocalDate.of(2025, 3, 21), shamsi, en)).isEqualTo("1 Farvardin 1404")
        assertThat(AppCalendar.sameYear(LocalDate.of(2025, 3, 20), LocalDate.of(2025, 3, 21), shamsi)).isFalse()
        assertThat(AppCalendar.sameYear(LocalDate.of(2025, 3, 20), LocalDate.of(2025, 3, 21), gregorian)).isTrue()
    }

    @Test
    fun `month buckets are Jalali months for shamsi and Gregorian otherwise`() {
        assertThat(AppCalendar.monthOf(LocalDate.of(2025, 3, 20), shamsi)).isEqualTo(YearMonth.of(1403, 12))
        assertThat(AppCalendar.monthOf(LocalDate.of(2025, 3, 21), shamsi)).isEqualTo(YearMonth.of(1404, 1))
        assertThat(AppCalendar.monthOf(LocalDate.of(2025, 3, 21), gregorian)).isEqualTo(YearMonth.of(2025, 3))
        assertThat(AppCalendar.monthShort(YearMonth.of(1404, 1), shamsi, en)).isEqualTo("Farvardin")
    }

    @Test
    fun `toggled flips both ways`() {
        assertThat(AppCalendar.toggled(CalendarSystem.GREGORIAN)).isEqualTo(CalendarSystem.SHAMSI)
        assertThat(AppCalendar.toggled(CalendarSystem.SHAMSI)).isEqualTo(CalendarSystem.GREGORIAN)
    }

    // RelativeTime: current-year versus other-year forms follow the chosen calendar.

    private val zone = ZoneId.of("Asia/Tehran")

    private fun ms(
        y: Int,
        m: Int,
        d: Int,
    ): Long =
        LocalDateTime
            .of(y, m, d, 12, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun strings(style: CalendarStyle) = RelativeTime.Strings("Today", "Yesterday", en, is24Hour = true, calendar = style)

    @Test
    fun `row time label shows day and month in the same year and adds the year otherwise`() {
        val now = ms(2025, 4, 20) // 31 Farvardin 1404
        // Same Jalali year: no year.
        assertThat(RelativeTime.format(ms(2025, 4, 1), strings(shamsi), now, zone)).isEqualTo("12 Farvardin")
        // Same Gregorian year but the previous Jalali year: year shown.
        assertThat(RelativeTime.format(ms(2025, 3, 10), strings(shamsi), now, zone)).isEqualTo("20 Esfand 1403")
        // The Gregorian rendering of the same two messages is unchanged.
        assertThat(RelativeTime.format(ms(2025, 4, 1), strings(gregorian), now, zone)).isEqualTo("1 Apr")
        assertThat(RelativeTime.format(ms(2025, 3, 10), strings(gregorian), now, zone)).isEqualTo("10 Mar")
        // Other Gregorian year.
        assertThat(RelativeTime.format(ms(2024, 3, 10), strings(gregorian), now, zone)).isEqualTo("10 Mar 2024")
    }

    @Test
    fun `relative words and weekday stay while only calendar dates change`() {
        val now = ms(2025, 4, 20)
        assertThat(RelativeTime.format(ms(2025, 4, 20), strings(shamsiFa), now, zone)).isEqualTo("12:00")
        assertThat(RelativeTime.format(ms(2025, 4, 19), strings(shamsiFa), now, zone)).isEqualTo("Yesterday")
        assertThat(RelativeTime.format(ms(2025, 4, 17), strings(shamsiFa), now, zone)).isEqualTo("Thu")
        assertThat(RelativeTime.dateLabel(ms(2025, 4, 20), strings(shamsiFa), now, zone)).isEqualTo("Today")
    }

    @Test
    fun `conversation date separator follows the calendar`() {
        val now = ms(2025, 4, 20)
        assertThat(RelativeTime.dateLabel(ms(2025, 3, 21), strings(shamsi), now, zone)).isEqualTo("1 Farvardin 1404")
        assertThat(RelativeTime.dateLabel(ms(2025, 3, 21), strings(gregorian), now, zone)).isEqualTo("21 March 2025")
        assertThat(RelativeTime.dateLabel(ms(2025, 3, 21), strings(shamsiFa), now, zone)).isEqualTo("۱ فروردین ۱۴۰۴")
    }
}
