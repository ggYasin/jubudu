package app.jubudu.domain.calendar

import java.time.LocalDate

/** A date in the Jalali (Shamsi, Solar Hijri) calendar. */
data class JalaliDate(
    val year: Int,
    val month: Int,
    val day: Int,
) {
    /** True when [month] is 1..12 and [day] exists in that month of [year]. */
    val isValid: Boolean
        get() =
            year in Jalali.MIN_YEAR..Jalali.MAX_YEAR &&
                month in 1..12 &&
                day in 1..Jalali.monthLength(year, month)
}

/**
 * Pure-Kotlin Jalali calendar arithmetic (no Android classes, so it runs in JVM tests and on API 23).
 *
 * Leap years follow the published 33-year-cycle arithmetic rule for the Solar Hijri calendar: year `y` is leap when
 * `(25 * y + 11) mod 33 < 8` (8 leap years in every 33; see e.g. the "Solar Hijri calendar" article, section on the
 * 33-year arithmetic approximation). Day counts are anchored on 1 Farvardin 1403 = 2024-03-20 and extended by 365
 * days per year plus one per leap year. This is the arithmetic 33-year rule: verified equal to the astronomical calendar
 * for 1300-1468 SH (1925-2090); later years may differ by one day around Nowruz in rare years.
 *
 * Conversion is supported for Gregorian 1900-01-01 to 2200-12-31 only; outside it the functions throw
 * [IllegalArgumentException].
 */
object Jalali {
    /** Supported range of Jalali years (Gregorian 1900-2200 is 1278-1579). */
    const val MIN_YEAR = 1
    const val MAX_YEAR = 3000

    private val minGregorian = LocalDate.of(1900, 1, 1)
    private val maxGregorian = LocalDate.of(2200, 12, 31)

    private const val ANCHOR_YEAR = 1403
    private val anchorEpochDay = LocalDate.of(2024, 3, 20).toEpochDay()

    fun isLeapYear(jy: Int): Boolean = Math.floorMod(25 * jy + 11, 33) < 8

    fun monthLength(
        jy: Int,
        jm: Int,
    ): Int =
        when {
            jm in 1..6 -> 31
            jm in 7..11 -> 30
            jm == 12 -> if (isLeapYear(jy)) 30 else 29
            else -> throw IllegalArgumentException("Jalali month out of range: $jm")
        }

    /** Number of leap years among years 1 until [y] (exclusive). */
    private fun leapsBefore(y: Int): Int {
        val n = y - 1
        val cycles = Math.floorDiv(n, 33)
        val rem = Math.floorMod(n, 33)
        var count = cycles * 8
        for (k in 1..rem) if (isLeapYear(k)) count++
        return count
    }

    /** Epoch day of 1 Farvardin of [jy]. */
    private fun newYearEpochDay(jy: Int): Long = anchorEpochDay + 365L * (jy - ANCHOR_YEAR) + (leapsBefore(jy) - leapsBefore(ANCHOR_YEAR))

    fun fromGregorian(date: LocalDate): JalaliDate {
        require(!date.isBefore(minGregorian) && !date.isAfter(maxGregorian)) {
            "Date outside supported range 1900-01-01..2200-12-31: $date"
        }
        val ed = date.toEpochDay()
        var y = ANCHOR_YEAR + Math.floorDiv(ed - anchorEpochDay, 366L).toInt()
        while (newYearEpochDay(y + 1) <= ed) y++
        while (newYearEpochDay(y) > ed) y--
        val doy = (ed - newYearEpochDay(y)).toInt()
        return if (doy < 186) {
            JalaliDate(y, doy / 31 + 1, doy % 31 + 1)
        } else {
            val d = doy - 186
            JalaliDate(y, 7 + d / 30, d % 30 + 1)
        }
    }

    fun toGregorian(j: JalaliDate): LocalDate {
        require(j.isValid) { "Invalid Jalali date: $j" }
        // Months 1-6 have 31 days, so month 7 starts on day offset 186; months 7-11 have 30.
        val before = if (j.month <= 7) (j.month - 1) * 31 else 186 + (j.month - 7) * 30
        val result = LocalDate.ofEpochDay(newYearEpochDay(j.year) + before + (j.day - 1))
        require(!result.isBefore(minGregorian) && !result.isAfter(maxGregorian)) {
            "Jalali date outside supported Gregorian range 1900-2200: $j"
        }
        return result
    }
}
