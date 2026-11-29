package app.jubudu.ui.common

import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.calendar.ShamsiDigits
import app.jubudu.domain.calendar.ShamsiMonthNames
import app.jubudu.ui.conversation.MessageMetadata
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
        assertThat(AppCalendar.dayMonthYear(d, shamsiFa, en)).isEqualTo("${FSI}۱ فروردین ۱۴۰۳$PDI")
        assertThat(AppCalendar.monthYear(AppCalendar.monthOf(d, shamsiFa), shamsiFa, en)).isEqualTo("${FSI}فروردین ۱۴۰۳$PDI")
        val mixed = CalendarStyle(CalendarSystem.SHAMSI, ShamsiMonthNames.PERSIAN, ShamsiDigits.ASCII)
        assertThat(AppCalendar.dayMonthYear(d, mixed, en)).isEqualTo("${FSI}1 فروردین 1403$PDI")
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
        assertThat(RelativeTime.dateLabel(ms(2025, 3, 21), strings(shamsiFa), now, zone)).isEqualTo("${FSI}۱ فروردین ۱۴۰۴$PDI")
    }

    // Bidi (M3): a date with Persian letters is one isolated unit, so English text around it keeps its order.

    private val fsi = "\u2068"
    private val pdi = "\u2069"

    @Test
    fun `every Persian-name date is wrapped in a first-strong isolate with the exact code points`() {
        val d = LocalDate.of(2024, 3, 20)
        val month = AppCalendar.monthOf(d, shamsiFa)
        val all =
            listOf(
                AppCalendar.dayMonth(d, shamsiFa, en),
                AppCalendar.dayMonthYear(d, shamsiFa, en),
                AppCalendar.fullDate(d, shamsiFa, en),
                AppCalendar.monthYear(month, shamsiFa, en),
                AppCalendar.monthShort(month, shamsiFa, en),
            )
        for (text in all) {
            assertThat(text.first()).isEqualTo('\u2068')
            assertThat(text.last()).isEqualTo('\u2069')
            assertThat(text.count { it == '\u2068' }).isEqualTo(1)
            assertThat(text.count { it == '\u2069' }).isEqualTo(1)
        }
        assertThat(all[0]).isEqualTo(fsi + "۱ فروردین" + pdi)
        assertThat(all[1]).isEqualTo(fsi + "۱ فروردین ۱۴۰۳" + pdi)
        assertThat(all[4]).isEqualTo(fsi + "فروردین" + pdi)
        // Placed in English text and next to a clock the date stays one unit.
        assertThat("Due ${all[0]}").isEqualTo("Due " + fsi + "۱ فروردین" + pdi)
    }

    @Test
    fun `Latin names and the Gregorian calendar carry no direction marks`() {
        val d = LocalDate.of(2024, 3, 20)
        val marks = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")
        for (style in listOf(gregorian, shamsi, CalendarStyle(CalendarSystem.SHAMSI, ShamsiMonthNames.LATIN, ShamsiDigits.PERSIAN))) {
            val month = AppCalendar.monthOf(d, style)
            val all =
                listOf(
                    AppCalendar.dayMonth(d, style, en),
                    AppCalendar.dayMonthYear(d, style, en),
                    AppCalendar.fullDate(d, style, en),
                    AppCalendar.monthYear(month, style, en),
                    AppCalendar.monthShort(month, style, en),
                )
            for (text in all) assertThat(marks.containsMatchIn(text)).isFalse()
        }
    }

    @Test
    fun `the metadata label keeps the isolated date before the clock`() {
        val label = MessageMetadata.timestampLabel(ms(2024, 3, 20), is24Hour = true, zone = zone, locale = en, calendar = shamsiFa)
        assertThat(label).isEqualTo(fsi + "۱ فروردین ۱۴۰۳" + pdi + ", 12:00")
    }

    // Time zone and midnight (the device zone decides the day, with zone rules).

    private fun instant(iso: String): Long =
        java.time.Instant
            .parse(iso)
            .toEpochMilli()

    @Test
    fun `23-30 on the last day of Esfand stays in Esfand and the next half hour is Farvardin`() {
        // 30 Esfand 1403 = 2025-03-20 (+03:30 Tehran, no DST in 2025).
        val late = instant("2025-03-20T20:00:00Z") // 23:30 Tehran
        val after = instant("2025-03-20T20:30:00Z") // 00:00 on 2025-03-21 Tehran
        assertThat(MessageMetadata.timestampLabel(late, true, zone, en, shamsi)).isEqualTo("30 Esfand 1403, 23:30")
        assertThat(MessageMetadata.timestampLabel(after, true, zone, en, shamsi)).isEqualTo("1 Farvardin 1404, 00:00")
        // The same instant is a different Jalali day in a zone far to the west.
        assertThat(MessageMetadata.timestampLabel(after, true, ZoneId.of("America/New_York"), en, shamsi))
            .isEqualTo("30 Esfand 1403, 16:30")
    }

    @Test
    fun `before 2022 Iran daylight saving moves a late-night instant to the right Shamsi day`() {
        // 2020-06-01 00:15 local time was IRDT (+04:30): the instant is 2020-05-31T19:45Z.
        val instant = instant("2020-05-31T19:45:00Z")
        assertThat(MessageMetadata.timestampLabel(instant, true, zone, en, shamsi)).isEqualTo("12 Khordad 1399, 00:15")
        // A fixed +03:30 offset (what a hard-coded zone would do) lands on the previous day.
        assertThat(MessageMetadata.timestampLabel(instant, true, java.time.ZoneOffset.ofHoursMinutes(3, 30), en, shamsi))
            .isEqualTo("11 Khordad 1399, 23:15")
    }

    private companion object {
        const val FSI = "\u2068"
        const val PDI = "\u2069"
    }
}
