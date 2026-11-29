package app.jubudu.domain.calendar

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class JalaliTest {
    private fun j(
        y: Int,
        m: Int,
        d: Int,
    ) = JalaliDate(y, m, d)

    private fun g(
        y: Int,
        m: Int,
        d: Int,
    ) = LocalDate.of(y, m, d)

    /** Nowruz dates, the Unix epoch and dates derived from them by month lengths (31 x6, 30 x5, Esfand 29/30). */
    private val known: List<Pair<JalaliDate, LocalDate>> =
        listOf(
            j(1348, 10, 11) to g(1970, 1, 1),
            j(1378, 10, 11) to g(2000, 1, 1),
            j(1402, 10, 11) to g(2024, 1, 1),
            j(1403, 10, 11) to g(2024, 12, 31),
            j(1403, 10, 12) to g(2025, 1, 1),
            j(1357, 11, 22) to g(1979, 2, 11),
            j(1368, 3, 14) to g(1989, 6, 4),
            j(1370, 1, 1) to g(1991, 3, 21),
            j(1379, 1, 1) to g(2000, 3, 20),
            j(1395, 1, 1) to g(2016, 3, 20),
            j(1398, 1, 1) to g(2019, 3, 21),
            j(1399, 1, 1) to g(2020, 3, 20),
            j(1399, 12, 29) to g(2021, 3, 19),
            j(1399, 12, 30) to g(2021, 3, 20),
            j(1400, 1, 1) to g(2021, 3, 21),
            j(1401, 1, 1) to g(2022, 3, 21),
            j(1402, 1, 1) to g(2023, 3, 21),
            j(1402, 7, 1) to g(2023, 9, 23),
            j(1402, 12, 29) to g(2024, 3, 19),
            j(1403, 1, 1) to g(2024, 3, 20),
            j(1403, 1, 31) to g(2024, 4, 19),
            j(1403, 2, 1) to g(2024, 4, 20),
            j(1403, 6, 31) to g(2024, 9, 21),
            j(1403, 7, 1) to g(2024, 9, 22),
            j(1403, 9, 30) to g(2024, 12, 20),
            j(1403, 10, 1) to g(2024, 12, 21),
            j(1403, 11, 1) to g(2025, 1, 20),
            j(1403, 11, 30) to g(2025, 2, 18),
            j(1403, 12, 1) to g(2025, 2, 19),
            j(1403, 12, 30) to g(2025, 3, 20),
            j(1404, 1, 1) to g(2025, 3, 21),
            j(1404, 1, 31) to g(2025, 4, 20),
            j(1404, 2, 1) to g(2025, 4, 21),
            j(1404, 10, 10) to g(2025, 12, 31),
            j(1404, 12, 29) to g(2026, 3, 20),
            j(1405, 1, 1) to g(2026, 3, 21),
            j(1405, 9, 8) to g(2026, 11, 29),
            j(1399, 11, 1) to g(2021, 1, 20),
            j(1399, 12, 1) to g(2021, 2, 19),
            j(1397, 1, 1) to g(2018, 3, 21),
            j(1396, 1, 1) to g(2017, 3, 21),
            j(1390, 1, 1) to g(2011, 3, 21),
            j(1380, 1, 1) to g(2001, 3, 21),
        )

    @Test
    fun knownPairsConvertBothWays() {
        assertThat(known.size).isAtLeast(40)
        for ((jd, gd) in known) {
            assertThat(Jalali.fromGregorian(gd)).isEqualTo(jd)
            assertThat(Jalali.toGregorian(jd)).isEqualTo(gd)
        }
    }

    @Test
    fun roundTripEveryDay1900To2200() {
        var d = g(1900, 1, 1)
        val end = g(2200, 12, 31)
        var prev: JalaliDate? = null
        while (!d.isAfter(end)) {
            val jd = Jalali.fromGregorian(d)
            assertThat(jd.isValid).isTrue()
            assertThat(Jalali.toGregorian(jd)).isEqualTo(d)
            // Consecutive days must be consecutive Jalali dates (strictly increasing).
            if (prev != null) {
                val next =
                    if (prev.day < Jalali.monthLength(prev.year, prev.month)) {
                        prev.copy(day = prev.day + 1)
                    } else if (prev.month < 12) {
                        JalaliDate(prev.year, prev.month + 1, 1)
                    } else {
                        JalaliDate(prev.year + 1, 1, 1)
                    }
                assertThat(jd).isEqualTo(next)
            }
            prev = jd
            d = d.plusDays(1)
        }
    }

    @Test
    fun monthLengths() {
        for (m in 1..6) assertThat(Jalali.monthLength(1404, m)).isEqualTo(31)
        for (m in 7..11) assertThat(Jalali.monthLength(1404, m)).isEqualTo(30)
        assertThat(Jalali.monthLength(1404, 12)).isEqualTo(29)
        assertThat(Jalali.monthLength(1403, 12)).isEqualTo(30)
        assertThat(Jalali.monthLength(1399, 12)).isEqualTo(30)
    }

    @Test
    fun leapYearsMatchConversion() {
        for (y in 1300..1500) {
            val esfand30 = Jalali.fromGregorian(Jalali.toGregorian(j(y, 12, 29)).plusDays(1))
            val leapByConversion = esfand30 == j(y, 12, 30)
            assertThat(Jalali.isLeapYear(y)).isEqualTo(leapByConversion)
        }
        assertThat(listOf(1399, 1403, 1408).all { Jalali.isLeapYear(it) }).isTrue()
        assertThat(listOf(1400, 1401, 1402, 1404).any { Jalali.isLeapYear(it) }).isFalse()
        assertThat((1300..1332).count { Jalali.isLeapYear(it) }).isEqualTo(8)
    }

    @Test
    fun validation() {
        assertThat(j(1404, 12, 30).isValid).isFalse()
        assertThat(j(1403, 12, 30).isValid).isTrue()
        assertThat(j(1404, 7, 31).isValid).isFalse()
        assertThat(j(1404, 6, 31).isValid).isTrue()
        assertThat(j(1404, 13, 1).isValid).isFalse()
        assertThat(j(1404, 0, 1).isValid).isFalse()
        assertThat(j(1404, 1, 0).isValid).isFalse()
    }

    @Test
    fun formatting() {
        val d = j(1405, 8, 10)
        val ascii = ShamsiFormatOptions(persianNames = true, persianDigits = false)
        assertThat(ShamsiText.dayMonth(d, ascii)).isEqualTo("10 آبان")
        assertThat(ShamsiText.dayMonth(d)).isEqualTo("۱۰ آبان")
        assertThat(ShamsiText.dayMonthYear(d)).isEqualTo("۱۰ آبان ۱۴۰۵")
        val latin = ShamsiFormatOptions(persianNames = false, persianDigits = false)
        assertThat(ShamsiText.dayMonthYear(d, latin)).isEqualTo("10 Aban 1405")
        assertThat(ShamsiText.numeric(j(1405, 1, 5), latin)).isEqualTo("1405/01/05")
        assertThat(ShamsiText.numeric(j(1405, 1, 5))).isEqualTo("۱۴۰۵/۰۱/۰۵")
        assertThat(ShamsiText.numeric(g(2026, 3, 21), latin)).isEqualTo("1405/01/01")
        assertThat(ShamsiText.dayMonth(g(2025, 3, 20).atTime(23, 30), latin)).isEqualTo("30 Esfand")
        assertThat(ShamsiText.dayMonthYear(g(1970, 1, 1).atStartOfDay(), latin)).isEqualTo("11 Dey 1348")
        assertThat(ShamsiText.persianMonthNames).hasSize(12)
        assertThat(ShamsiText.latinMonthNames).hasSize(12)
        assertThat(ShamsiText.persianMonthNames.first()).isEqualTo("فروردین")
        assertThat(ShamsiText.persianMonthNames.last()).isEqualTo("اسفند")
    }

    @Test
    fun parsing() {
        assertThat(ShamsiText.parseNumeric("1405/08/10")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("1405/8/1")).isEqualTo(j(1405, 8, 1))
        assertThat(ShamsiText.parseNumeric("05/08/10")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("99/12/29")).isEqualTo(j(1399, 12, 29))
        assertThat(ShamsiText.parseNumeric("50/01/01")).isEqualTo(j(1450, 1, 1))
        assertThat(ShamsiText.parseNumeric("51/01/01")).isEqualTo(j(1351, 1, 1))
        assertThat(ShamsiText.parseNumeric("99/12/29", 1399)).isEqualTo(j(1399, 12, 29))
        assertThat(ShamsiText.parseNumeric("99/12/29", 1405)).isEqualTo(j(1399, 12, 29))
        assertThat(ShamsiText.parseNumeric("05/08/10", 1405)).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("01/01/01", 1399)).isEqualTo(j(1401, 1, 1))
        assertThat(ShamsiText.parseNumeric("1405/08/10", 1399)).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("\u200F۱۴۰۵/۰۸/۱۰\u200E")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("\u2066 1405/08/10 \u2069")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("2024/03/20")).isNull()
        assertThat(ShamsiText.parseNumeric("20/03/2024")).isNull()
        assertThat(ShamsiText.parseNumeric("1299/01/01")).isNull()
        assertThat(ShamsiText.parseNumeric("1500/01/01")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/008/10")).isNull()
        assertThat(ShamsiText.parseNumeric("10/08/1405")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("1405-08-10")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("1405.08.10")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric(" ۱۴۰۵/۰۸/۱۰ ")).isEqualTo(j(1405, 8, 10))
        assertThat(ShamsiText.parseNumeric("1403/12/30")).isEqualTo(j(1403, 12, 30))
        assertThat(ShamsiText.parseNumeric("1404/12/30")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/07/31")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/13/01")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/00/10")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/08")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/08/10/1")).isNull()
        assertThat(ShamsiText.parseNumeric("abcd/08/10")).isNull()
        assertThat(ShamsiText.parseNumeric("")).isNull()
        assertThat(ShamsiText.parseNumeric("1405//10")).isNull()
        assertThat(ShamsiText.parseNumeric("1405/03/20/")).isNull()
        assertThat(ShamsiText.parseNumeric("1/2/3")).isNull()
        assertThat(ShamsiText.parseNumeric("12345/08/10")).isNull()
    }

    @Test
    fun outOfRangeAndBadMonth() {
        assertThrows(IllegalArgumentException::class.java) { Jalali.fromGregorian(g(1899, 12, 31)) }
        assertThrows(IllegalArgumentException::class.java) { Jalali.fromGregorian(g(2201, 1, 1)) }
        assertThrows(IllegalArgumentException::class.java) { Jalali.fromGregorian(g(-999999, 1, 1)) }
        assertThrows(IllegalArgumentException::class.java) { Jalali.toGregorian(j(1200, 1, 1)) }
        assertThrows(IllegalArgumentException::class.java) { Jalali.toGregorian(j(1404, 13, 1)) }
        assertThrows(IllegalArgumentException::class.java) { ShamsiText.monthName(0) }
        assertThrows(IllegalArgumentException::class.java) { ShamsiText.monthName(13) }
    }
}
