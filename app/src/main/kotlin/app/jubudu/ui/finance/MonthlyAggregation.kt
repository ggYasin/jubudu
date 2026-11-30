package app.jubudu.ui.finance

import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.db.TransactionFlags
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.model.CurrencyCatalog
import app.jubudu.domain.model.TransactionType
import app.jubudu.ui.common.AppCalendar
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/**
 * One month's debit/credit totals for the hand-rolled bar chart - in ONE
 * [currency]; rows in any other currency are counted in
 * [otherCurrencyCount] and never added to the bars.
 */
data class MonthlyTotals(
    val month: YearMonth,
    val debits: Double,
    val credits: Double,
    val currency: String = CurrencyCatalog.INR_CODE,
    val otherCurrencyCount: Int = 0,
) {
    /**
     * "Jun" - the bar's axis label, with the month name in [locale] (the display locale), or the Shamsi month name
     * when [calendar] is Shamsi (then [month] holds a Jalali year and month, see [AppCalendar.monthOf]).
     */
    fun label(
        locale: Locale,
        calendar: CalendarStyle,
    ): String = AppCalendar.monthShort(month, calendar, locale)

    /** "June 2026" - used by the selection details row and bar accessibility labels. */
    fun fullLabel(
        locale: Locale,
        calendar: CalendarStyle,
    ): String = AppCalendar.monthYear(month, calendar, locale)
}

/** Pure aggregation of transactions into month buckets (chart + list headers). */
object MonthlyAggregation {
    /**
     * Totals for the last [months] calendar months ending at [endMonth],
     * oldest first; months with no transactions produce zero rows.
     */
    fun lastMonths(
        transactions: List<TransactionEntity>,
        months: Int,
        endMonth: YearMonth,
        zone: ZoneId = ZoneId.systemDefault(),
        /** The calendar the buckets follow: Shamsi buckets are Jalali months (F13); [endMonth] must be in the same calendar. */
        calendar: CalendarStyle,
        /**
         * The currency the bars are drawn in - one axis, one currency. Defaults
         * to the dominant currency of [transactions] (see
         * [MonthSummary.dominantCurrency]); rows in any other currency are
         * counted per month, never summed.
         */
        currency: String = MonthSummary.dominantCurrency(transactions),
    ): List<MonthlyTotals> {
        val byMonth = transactions.groupBy { monthOf(it, zone, calendar) }
        return (months - 1 downTo 0).map { back ->
            val month = endMonth.minusMonths(back.toLong())
            // Paired own-account transfers and user-excluded rows are not spending or income (finance-port-spec 4.5).
            val counted = byMonth[month].orEmpty().filter { it.flags and TransactionFlags.OUT_OF_TOTALS == 0 }
            val (txs, other) = counted.partition { it.currency == currency }
            MonthlyTotals(
                month = month,
                debits = txs.filter { it.type == TransactionType.DEBIT }.sumOf { it.amount },
                credits = txs.filter { it.type == TransactionType.CREDIT }.sumOf { it.amount },
                currency = currency,
                otherCurrencyCount = other.size,
            )
        }
    }

    private fun monthOf(
        transaction: TransactionEntity,
        zone: ZoneId,
        calendar: CalendarStyle,
    ): YearMonth = AppCalendar.monthOf(Instant.ofEpochMilli(transaction.timestamp).atZone(zone).toLocalDate(), calendar)

    /** Transactions grouped by calendar month, newest month first, order inside preserved. */
    fun groupByMonth(
        transactions: List<TransactionEntity>,
        zone: ZoneId = ZoneId.systemDefault(),
        calendar: CalendarStyle,
    ): List<Pair<YearMonth, List<TransactionEntity>>> =
        transactions
            .groupBy { monthOf(it, zone, calendar) }
            .toList()
            .sortedByDescending { it.first }

    /**
     * Net amount (credits − debits) across the [transactions] denominated in
     * [currency] (default: their dominant currency); other currencies are
     * never folded in.
     */
    fun net(
        transactions: List<TransactionEntity>,
        currency: String = MonthSummary.dominantCurrency(transactions),
    ): Double =
        transactions
            .filter { it.currency == currency }
            .sumOf { if (it.type == TransactionType.CREDIT) it.amount else -it.amount }
}
