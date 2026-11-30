package app.jubudu.data.repository

import androidx.room.withTransaction
import app.jubudu.data.db.FinanceOverrideEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.domain.model.MerchantCategory
import kotlinx.serialization.json.Json

/** One user correction of an Iranian finance row (finance-port-spec 4.4). */
sealed interface FinanceCorrection {
    /** The user's title instead of the merchant. */
    data class Title(
        val title: String,
    ) : FinanceCorrection

    data class Category(
        val category: MerchantCategory,
    ) : FinanceCorrection

    /** True: leave the month totals; false: count it again. */
    data class Excluded(
        val excluded: Boolean,
    ) : FinanceCorrection

    /** "Not a transaction": the row is removed, the message stays. */
    data object NotTransaction : FinanceCorrection

    /** True: between my accounts; false: not an own transfer. */
    data class OwnTransfer(
        val own: Boolean,
    ) : FinanceCorrection
}

/**
 * Stores a correction in `finance_overrides` (keyed by the message, so it survives every re-derivation) and applies it to
 * the live row at once. The amount, direction, balance and date are the bank's and cannot be corrected.
 */
class FinanceCorrections(
    private val database: JubuduDatabase,
    json: Json,
) {
    private val persistence = IrFinancePersistence(database, json)

    suspend fun apply(
        transactionId: Long,
        correction: FinanceCorrection,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        database.withTransaction {
            val tx = database.transactionDao().findById(transactionId) ?: return@withTransaction
            val old = database.financeOverrideDao().get(tx.rawSmsId) ?: FinanceOverrideEntity(tx.rawSmsId, updatedAt = nowMs)
            val updated =
                when (correction) {
                    is FinanceCorrection.Title -> old.copy(title = correction.title.trim().ifEmpty { null })
                    is FinanceCorrection.Category -> old.copy(category = correction.category.name)
                    is FinanceCorrection.Excluded -> old.copy(excluded = correction.excluded)
                    is FinanceCorrection.OwnTransfer -> old.copy(ownTransfer = correction.own)
                    FinanceCorrection.NotTransaction -> old.copy(notFinance = true)
                }.copy(updatedAt = nowMs)
            database.financeOverrideDao().upsert(updated)
            if (correction == FinanceCorrection.NotTransaction) {
                database.transactionDao().deleteByRawSmsId(tx.rawSmsId)
            } else {
                persistence.applyOverrides(tx.id)
            }
        }
    }

    /** The account's own name ("Salary"); blank clears it. */
    suspend fun setNickname(
        accountId: Long,
        nickname: String?,
    ) {
        val account = database.accountDao().findById(accountId) ?: return
        database.accountDao().update(account.copy(nickname = nickname?.trim()?.ifEmpty { null }))
    }
}
