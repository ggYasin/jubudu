package app.jubudu.domain.irfinance

import app.jubudu.domain.calendar.Jalali
import app.jubudu.domain.calendar.JalaliDate
import app.jubudu.domain.calendar.ShamsiText
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import kotlin.random.Random

class IrDateTest {
    private fun at(
        jy: Int,
        jm: Int,
        jd: Int,
        h: Int,
        m: Int,
        s: Int = 0,
    ): Long {
        val local = LocalDateTime.of(Jalali.toGregorian(JalaliDate(jy, jm, jd)), java.time.LocalTime.of(h, m, s))
        return local.atZone(IrDate.ZONE).toInstant().toEpochMilli()
    }

    @Test
    fun `a full date and time is the body time`() {
        val received = at(1400, 1, 2, 3, 4, 40)
        val r = IrDate.resolve("1400/01/2", "03:04:05", IrDateFormat.DATE, received)
        assertThat(r).isEqualTo(IrInstant(at(1400, 1, 2, 3, 4, 5), TimeSource.BODY))
    }

    @Test
    fun `a two digit year is resolved near the receive year`() {
        val r = IrDate.resolve("00/01/02", "13:14", IrDateFormat.DATE, at(1400, 1, 2, 13, 20))
        assertThat(r).isEqualTo(IrInstant(at(1400, 1, 2, 13, 14), TimeSource.BODY))
        val old = IrDate.resolve("99/12/28", "09:10", IrDateFormat.DATE, at(1399, 12, 28, 9, 12))
        assertThat(old.epochMillis).isEqualTo(at(1399, 12, 28, 9, 10))
    }

    @Test
    fun `day first dates and persian digits work`() {
        val r = IrDate.resolve("۰۱/۰۲/۱۴۰۱", "۰۳:۰۴:۰۵", IrDateFormat.DATE, at(1401, 2, 1, 3, 5))
        assertThat(r.epochMillis).isEqualTo(at(1401, 2, 1, 3, 4, 5))
    }

    @Test
    fun `a yearless date across Nowruz takes the previous year`() {
        // 12/29 received 1401-01-01 00:10 -> 1400/12/29 23:50
        val r = IrDate.resolve("12/29", "23:50", IrDateFormat.MONTH_DAY, at(1401, 1, 1, 0, 10))
        assertThat(r).isEqualTo(IrInstant(at(1400, 12, 29, 23, 50), TimeSource.BODY))
    }

    @Test
    fun `a yearless MMDD date`() {
        val r = IrDate.resolve("0105", "10:00", IrDateFormat.MMDD, at(1402, 1, 5, 10, 2))
        assertThat(r.epochMillis).isEqualTo(at(1402, 1, 5, 10, 0))
    }

    @Test
    fun `a time only message near midnight picks the day nearest to the receive time`() {
        // code sent 23:59, message stored 00:01 of the next day
        val r = IrDate.resolve(null, "23:59", IrDateFormat.DATE, at(1403, 5, 11, 0, 1))
        assertThat(r).isEqualTo(IrInstant(at(1403, 5, 10, 23, 59), TimeSource.BODY))
        val same = IrDate.resolve(null, "12:13", IrDateFormat.DATE, at(1403, 5, 10, 12, 14))
        assertThat(same.epochMillis).isEqualTo(at(1403, 5, 10, 12, 13))
    }

    @Test
    fun `a date without a time is midnight with the date only source`() {
        val r = IrDate.resolve("1403/05/10", null, IrDateFormat.DATE, at(1403, 5, 10, 12, 0))
        assertThat(r).isEqualTo(IrInstant(at(1403, 5, 10, 0, 0), TimeSource.DATE_ONLY))
    }

    @Test
    fun `impossible or far dates fall back to the receive time`() {
        val received = at(1400, 6, 1, 12, 0)
        // 30 Esfand 1399 is valid (leap) but 1400/12/30 is not (1400 is not a leap year)
        assertThat(IrDate.resolve("1400/12/30", "10:00", IrDateFormat.DATE, received)).isEqualTo(IrInstant(received, TimeSource.RECEIVED))
        assertThat(IrDate.resolve("2024/03/20", "10:00", IrDateFormat.DATE, received).source).isEqualTo(TimeSource.RECEIVED)
        assertThat(IrDate.resolve("1400/06/01", "24:00", IrDateFormat.DATE, received).source).isEqualTo(TimeSource.RECEIVED)
        assertThat(IrDate.resolve("1400/06/01", "10:61", IrDateFormat.DATE, received).source).isEqualTo(TimeSource.RECEIVED)
        // an old message re-sent: 99/07/08 received in 1404 is more than 2 days away
        val later = at(1404, 7, 8, 12, 0)
        assertThat(IrDate.resolve("99/07/08", "10:00", IrDateFormat.DATE, later)).isEqualTo(IrInstant(later, TimeSource.RECEIVED))
        assertThat(IrDate.resolve(null, null, IrDateFormat.DATE, received).source).isEqualTo(TimeSource.RECEIVED)
    }

    @Test
    fun `a date more than a day in the future is not accepted`() {
        val received = at(1400, 6, 1, 12, 0)
        assertThat(IrDate.resolve("1400/06/03", "10:00", IrDateFormat.DATE, received).source).isEqualTo(TimeSource.RECEIVED)
    }

    @Test
    fun `daylight saving gap and repeated hour follow the zone rules`() {
        val rules = IrDate.ZONE.rules
        val from = Instant.parse("2018-01-01T00:00:00Z")
        val to = Instant.parse("2023-01-01T00:00:00Z")
        val transitions = rules.transitions.filter { it.instant.isAfter(from) && it.instant.isBefore(to) }
        val gap = transitions.first { it.isGap }
        val overlap = transitions.first { it.isOverlap }

        // spring gap: a wall time inside the gap moves forward by the gap length
        val inGap = gap.dateTimeBefore.plusMinutes(10)
        val gapReceived = gap.instant.toEpochMilli()
        val g =
            IrDate.resolve(
                ShamsiText.numeric(inGap.toLocalDate()),
                "%02d:%02d:00".format(inGap.hour, inGap.minute),
                IrDateFormat.DATE,
                gapReceived,
            )
        assertThat(g.epochMillis).isEqualTo(inGap.atZone(IrDate.ZONE).toInstant().toEpochMilli())

        // autumn repeated hour: the offset nearest to the receive time wins, so the two readings differ by the overlap
        val wall = overlap.dateTimeAfter.plusMinutes(10)
        val dateText = ShamsiText.numeric(wall.toLocalDate())
        val timeText = "%02d:%02d:00".format(wall.hour, wall.minute)
        val firstPass = overlap.instant.toEpochMilli() - 45 * 60_000
        val secondPass = overlap.instant.toEpochMilli() + 15 * 60_000
        val a = IrDate.resolve(dateText, timeText, IrDateFormat.DATE, firstPass)
        val b = IrDate.resolve(dateText, timeText, IrDateFormat.DATE, secondPass)
        assertThat(b.epochMillis - a.epochMillis).isEqualTo(overlap.duration.abs().toMillis())
    }

    @Test
    fun `body time is in the Tehran zone not the device zone`() {
        val received = at(1402, 7, 15, 9, 0)
        val r = IrDate.resolve("1402/07/15", "09:00:00", IrDateFormat.DATE, received)
        val local = Instant.ofEpochMilli(r.epochMillis).atZone(IrDate.ZONE)
        assertThat(local.hour).isEqualTo(9)
    }

    /** P6: printed in every template format, a random Tehran instant resolves back, with the receive time within 10 minutes. */
    @Test
    fun `date round trip over Jalali 1395 to 1410`() {
        val random = Random(20261130)
        val start = at(1395, 1, 1, 0, 0)
        val end = at(1410, 12, 29, 23, 59)
        repeat(4_000) {
            val instant = start + random.nextLong(end - start)
            val whole = instant - Math.floorMod(instant, 1000L)
            val received = whole + random.nextLong(-600_000L, 600_001L)
            val local = Instant.ofEpochMilli(whole).atZone(IrDate.ZONE)
            val j = Jalali.fromGregorian(local.toLocalDate())
            val time = "%02d:%02d:%02d".format(local.hour, local.minute, local.second)
            val y4 = j.year.toString()
            val y2 = "%02d".format(j.year % 100)
            val mm = "%02d".format(j.month)
            val dd = "%02d".format(j.day)
            val cases =
                listOf(
                    Triple("$y4/$mm/${j.day}", IrDateFormat.DATE, time),
                    Triple("$y2/$mm/$dd", IrDateFormat.DATE, time),
                    Triple("$dd/$mm/$y4", IrDateFormat.DATE, time),
                    Triple("$mm/$dd", IrDateFormat.MONTH_DAY, time),
                    Triple("$mm$dd", IrDateFormat.MMDD, time),
                )
            for ((text, format, t) in cases) {
                val r = IrDate.resolve(ShamsiText.toPersianDigits(text).takeIf { random.nextBoolean() } ?: text, t, format, received)
                assertThat(r.source).isEqualTo(TimeSource.BODY)
                assertThat(r.epochMillis).isEqualTo(whole)
            }
            val timeOnly = IrDate.resolve(null, time, IrDateFormat.DATE, received)
            assertThat(timeOnly.epochMillis).isEqualTo(whole)
        }
    }
}
