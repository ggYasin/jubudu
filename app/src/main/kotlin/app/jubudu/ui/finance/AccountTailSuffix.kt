package app.jubudu.ui.finance

import app.jubudu.data.db.AccountEntity

/**
 * Tells apart accounts of one bank whose last four digits are equal: " (1)", " (2)" ... in creation order.
 * An account with a unique tail (or no digits) gets no suffix.
 */
object AccountTailSuffix {
    fun of(accounts: List<AccountEntity>): Map<Long, String> {
        val out = HashMap<Long, String>()
        accounts
            .filter { IranFinanceDisplay.accountTail(it.accountNumber).isNotEmpty() }
            .groupBy { it.bankName to IranFinanceDisplay.accountTail(it.accountNumber) }
            .values
            .filter { it.size > 1 }
            .forEach { group ->
                group.sortedBy { it.id }.forEachIndexed { i, a -> out[a.id] = " (${i + 1})" }
            }
        return out
    }
}
