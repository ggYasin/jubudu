package app.jubudu.ui.common

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.ConfigurationCompat
import app.jubudu.R
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.model.TimeFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Formats message timestamps the way inbox rows expect ("14:05", "Yesterday",
 * "Tue", "12 Mar"), in the app's language: the words come from string
 * resources and the weekday/month names from the display locale, both
 * carried in [Strings]. This object stays pure - it never reads a Context
 * itself - so the formatting is unit-testable with an explicit [Strings].
 */
object RelativeTime {
    /**
     * The user-dependent half of a relative time: the two words that are
     * not dates at all, the [locale] whose day and month names are used, and
     * whether a same-day row writes its clock as "14:05" or "2:05 pm"
     * ([is24Hour], resolved from the user's [TimeFormat] by [ClockFormat]).
     * Build it with [from] (or [rememberRelativeTimeStrings] in composition);
     * tests construct it directly. There is deliberately no way to build one
     * without a [TimeFormat]: every clock in the app goes through the same
     * resolver (GitHub #158).
     */
    class Strings(
        val today: String,
        val yesterday: String,
        val locale: Locale,
        val is24Hour: Boolean,
        /** Calendar of the date forms (F13); relative words and weekdays are calendar-neutral. */
        val calendar: CalendarStyle,
    ) {
        companion object {
            /**
             * Resolved against [context]'s current resources, so it follows
             * the app language, and against the user's [timeFormat].
             */
            fun from(
                context: Context,
                timeFormat: TimeFormat,
                calendar: CalendarStyle,
            ): Strings =
                Strings(
                    today = context.getString(R.string.date_today),
                    yesterday = context.getString(R.string.date_yesterday),
                    locale = displayLocale(context),
                    is24Hour = ClockFormat.is24Hour(context, timeFormat),
                    calendar = calendar,
                )
        }
    }

    // No patterns here: clocks live in ClockFormat, calendar dates in AppCalendar.

    fun format(
        timestampMs: Long,
        strings: Strings,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val then = Instant.ofEpochMilli(timestampMs).atZone(zone)
        val thenDate = then.toLocalDate()
        val nowDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val locale = strings.locale
        return when {
            thenDate == nowDate -> ClockFormat.clock(then, strings.is24Hour, locale)
            thenDate == nowDate.minusDays(1) -> strings.yesterday
            thenDate.isAfter(nowDate.minusDays(7)) -> AppCalendar.weekday(then, locale)
            AppCalendar.sameYear(thenDate, nowDate, strings.calendar) -> AppCalendar.dayMonth(thenDate, strings.calendar, locale)
            else -> AppCalendar.dayMonthYear(thenDate, strings.calendar, locale)
        }
    }

    /** The "Clock time" row style (F21): the clock for today's messages, a calendar date for older ones. */
    fun clockOrDate(
        timestampMs: Long,
        strings: Strings,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val then = Instant.ofEpochMilli(timestampMs).atZone(zone)
        val thenDate = then.toLocalDate()
        val nowDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return when {
            thenDate == nowDate -> ClockFormat.clock(then, strings.is24Hour, strings.locale)
            AppCalendar.sameYear(thenDate, nowDate, strings.calendar) -> AppCalendar.dayMonth(thenDate, strings.calendar, strings.locale)
            else -> AppCalendar.dayMonthYear(thenDate, strings.calendar, strings.locale)
        }
    }

    /** Date-separator label for conversation view ("Today", "Yesterday", "12 March 2026"). */
    fun dateLabel(
        timestampMs: Long,
        strings: Strings,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val thenDate = Instant.ofEpochMilli(timestampMs).atZone(zone).toLocalDate()
        val nowDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return when (thenDate) {
            nowDate -> strings.today
            nowDate.minusDays(1) -> strings.yesterday
            else -> AppCalendar.fullDate(thenDate, strings.calendar, strings.locale)
        }
    }

    /** True when both timestamps fall on the same calendar day. */
    fun sameDay(
        aMs: Long,
        bMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean = toLocalDate(aMs, zone) == toLocalDate(bMs, zone)

    private fun toLocalDate(
        ms: Long,
        zone: ZoneId,
    ): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
}

/**
 * The locale user-facing dates, times and numbers are rendered in: the
 * app's language (the Android 13+ per-app setting, else the system's), read
 * from [context]'s resources so it is the same locale its strings resolve in.
 * This is the DISPLAY locale - anything parsed, stored, compared or written
 * into a file name keeps its own fixed locale (see `BackupFileNames`,
 * `ReminderParser`).
 */
fun displayLocale(context: Context): Locale = ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()

/** [displayLocale] in composition - recomputed when the configuration (language) changes. */
@Composable
fun rememberDisplayLocale(): Locale {
    val configuration = LocalConfiguration.current
    return remember(configuration) { ConfigurationCompat.getLocales(configuration)[0] ?: Locale.getDefault() }
}

/**
 * [RelativeTime.Strings] for composition - recomputed when the configuration
 * (language) or the user's [LocalTimeFormat] changes.
 */
@Composable
fun rememberRelativeTimeStrings(): RelativeTime.Strings {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val timeFormat = LocalTimeFormat.current
    val calendar = LocalCalendarStyle.current
    return remember(configuration, timeFormat, calendar) { RelativeTime.Strings.from(context, timeFormat, calendar) }
}
