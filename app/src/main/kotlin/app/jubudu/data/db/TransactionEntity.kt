package app.jubudu.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.jubudu.domain.model.CurrencyCatalog
import app.jubudu.domain.model.MerchantCategory
import app.jubudu.domain.model.TransactionType

/** A financial transaction extracted from an SMS. */
@Entity(
    tableName = "transactions",
    indices = [
        Index("accountNumber"),
        Index("rawSmsId"),
        Index("timestamp"),
        Index("accountId"),
        Index("referenceNumber"),
    ],
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amount: Double,
    /**
     * ISO 4217 code of [amount]. Added in v23 with the default `INR`: every
     * row stored before then was parsed under the rupee assumption, so the
     * migration marks it INR and leaves the amount untouched - guessing
     * another currency for old rows, or rewriting their figures, would
     * silently change people's recorded history. Totals are only ever
     * summed within one currency (see [app.jubudu.ui.finance.MonthSummary]).
     */
    @ColumnInfo(defaultValue = CurrencyCatalog.INR_CODE)
    val currency: String = CurrencyCatalog.INR_CODE,
    val type: TransactionType,
    val merchantName: String? = null,
    /** Last 4 digits of the source account or card. */
    val accountNumber: String,
    val bankName: String,
    /**
     * Row id of the owning [AccountEntity], resolved ONCE at ingestion by
     * (canonical bank, last-4). Null when no confident owner exists - a
     * last-4 alone is NOT an identity: the same tail can legitimately
     * exist at several banks, and matching on it cross-contaminated
     * account screens. Read paths key on this id and only fall back to
     * the exact (accountNumber, bankName) pair, never the number alone.
     */
    val accountId: Long? = null,
    /** Transaction time as epoch milliseconds. */
    val timestamp: Long,
    /** Available balance after the transaction, when mentioned in the SMS. */
    val balance: Double? = null,
    val referenceNumber: String? = null,
    val category: MerchantCategory = MerchantCategory.OTHER,
    /** Row id of the originating message in the messages table. */
    val rawSmsId: Long,
    /** Free-form note added by the user. */
    val note: String? = null,
    /** Iranian operation kind (purchase, card-transfer, bill, own-transfer, ...); null for every other row. */
    val kind: String? = null,
    /** `fin:<bank>:<template>` or `fin:generic`; null for rows of the host parsers. */
    val ruleId: String? = null,
    /** `messages.id` of the dynamic password that gave the merchant (join exclusivity). */
    val merchantSourceSmsId: Long? = null,
    /** Bit set, see [TransactionFlags]. */
    @ColumnInfo(defaultValue = "0") val flags: Int = 0,
)

/** Bits of [TransactionEntity.flags] (finance-port-spec 4.2; bit 5 is the user's "exclude from totals"). */
object TransactionFlags {
    const val MERCHANT_UNCERTAIN = 1
    const val SENDER_UNVERIFIED = 1 shl 1
    const val TIME_FROM_RECEIVE = 1 shl 2
    const val OWN_TRANSFER = 1 shl 3
    const val GENERIC_PARSE = 1 shl 4
    const val USER_EXCLUDED = 1 shl 5

    /** Rows with any of these bits leave the month totals (own-account pairs, user exclusions). */
    const val OUT_OF_TOTALS = OWN_TRANSFER or USER_EXCLUDED
}
