package app.jubudu.data.repository

import androidx.room.withTransaction
import app.jubudu.data.db.FinanceOverrideEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.TransactionEntity
import app.jubudu.domain.model.MerchantCategory
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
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

    /** Back to the derived merchant: drops the user's title. */
    data object ResetTitle : FinanceCorrection

    /** Back to the derived category: drops the user's category. */
    data object ResetCategory : FinanceCorrection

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
    private val json: Json,
    /** The pack's category of a merchant name (a `MerchantCategory` name), or null; used to restore a reset category. */
    private val merchantCategory: suspend (String) -> String? = { null },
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
                    FinanceCorrection.ResetTitle -> old.copy(title = null)
                    FinanceCorrection.ResetCategory -> old.copy(category = null)
                    is FinanceCorrection.Excluded -> old.copy(excluded = correction.excluded)
                    is FinanceCorrection.OwnTransfer -> old.copy(ownTransfer = correction.own)
                    FinanceCorrection.NotTransaction -> old.copy(notFinance = true)
                }.copy(updatedAt = nowMs)
            database.financeOverrideDao().upsert(updated)
            if (correction == FinanceCorrection.NotTransaction) {
                database.transactionDao().deleteByRawSmsId(tx.rawSmsId)
            } else {
                if (correction == FinanceCorrection.ResetTitle || correction == FinanceCorrection.ResetCategory) {
                    restoreDerived(tx, correction)
                }
                persistence.applyOverrides(tx.id)
            }
        }
    }

    /**
     * Puts the derived value back before the remaining overrides are applied. The merchant the join found is kept in
     * the message's extracted data (the user's title never writes there); its category comes from the pack.
     */
    private suspend fun restoreDerived(
        tx: TransactionEntity,
        correction: FinanceCorrection,
    ) {
        val merchant = derivedMerchant(tx)
        val updated =
            if (correction == FinanceCorrection.ResetTitle) {
                tx.copy(merchantName = merchant)
            } else {
                val name = merchant?.let { merchantCategory(it) }
                val category = MerchantCategory.entries.firstOrNull { it.name == name }
                tx.copy(category = category ?: MerchantCategory.OTHER)
            }
        database.transactionDao().update(updated)
    }

    private suspend fun derivedMerchant(tx: TransactionEntity): String? {
        val message = database.messageDao().getById(tx.rawSmsId) ?: return null
        val raw = message.extractedDataJson ?: return null
        val serializer = MapSerializer(String.serializer(), String.serializer())
        val map = runCatching { json.decodeFromString(serializer, raw) }.getOrNull()
        return map?.get("merchant")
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
