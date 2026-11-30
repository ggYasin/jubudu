package app.jubudu.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A user correction of one derived finance row (finance-port-spec 4.2, 4.4), keyed by the message it came from so it
 * survives every re-derivation. Null fields mean "no correction".
 */
@Entity(tableName = "finance_overrides")
data class FinanceOverrideEntity(
    @PrimaryKey val rawSmsId: Long,
    /** The user's title (replaces the merchant). */
    val title: String? = null,
    /** A [app.jubudu.domain.model.MerchantCategory] name. */
    val category: String? = null,
    /** True = excluded from totals; false = forced included; null = untouched. */
    val excluded: Boolean? = null,
    /** "Not a transaction": no row is derived (the message stays). */
    @ColumnInfo(defaultValue = "0") val notFinance: Boolean = false,
    /** True = between my accounts; false = not an own transfer; null = automatic pairing. */
    val ownTransfer: Boolean? = null,
    val updatedAt: Long,
)
