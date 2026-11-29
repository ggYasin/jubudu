package app.jubudu.ui.finance

import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.TransactionEntity
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.model.AccountType
import app.jubudu.domain.model.FinanceTab
import app.jubudu.ui.common.AppCalendar
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** Badge counts for the Finance filter pills, derived off the main thread in the ViewModel. */
object FinancePills {
    /**
     * Accounts = bank accounts and wallets, Credit cards = credit card
     * accounts, Transactions = transactions dated inside [month], a month of the calendar of [calendar] (a Jalali
     * month when Shamsi is on, see [AppCalendar.monthOf]; build [month] with the same style).
     */
    fun counts(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        month: YearMonth,
        calendar: CalendarStyle,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Map<FinanceTab, Int> {
        val cards = accounts.count { it.type == AccountType.CREDIT_CARD }
        val monthTxs =
            transactions.filter {
                AppCalendar.monthOf(Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate(), calendar) == month
            }
        return mapOf(
            FinanceTab.ACCOUNTS to (accounts.size - cards),
            FinanceTab.CREDIT_CARDS to cards,
            FinanceTab.TRANSACTIONS to monthTxs.size,
            FinanceTab.RECHARGES to monthTxs.count(RechargeTransactions::isRecharge),
        )
    }
}
