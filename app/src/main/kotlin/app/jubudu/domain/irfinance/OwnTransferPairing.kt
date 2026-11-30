package app.jubudu.domain.irfinance

/** A ledger row as the pairing sees it. */
data class PairingRow(
    val id: Long,
    val accountKey: String,
    val direction: IrDirection,
    val amountRial: Long,
    val occurredAt: Long,
    /** Already part of a pair (a stored `own-transfer`), or the user undid pairing for it (then pass [excluded]). */
    val paired: Boolean = false,
    /** The user forced "not an own transfer" for this row. */
    val excluded: Boolean = false,
)

/**
 * Own-account transfer pairing (finance-port-spec 4.5): a debit on account A and a credit on a different account B,
 * the same amount, the credit 0..10 minutes after the debit, neither paired already. Pure function.
 */
object OwnTransferPairing {
    const val WINDOW_MS = 10L * 60 * 1000

    /**
     * The new pairs as (debit id, credit id). Debits are taken oldest first and each takes the earliest matching credit;
     * a row is in at most one pair. When [knownAccounts] is given, both account keys must be in it.
     */
    fun pair(
        rows: List<PairingRow>,
        knownAccounts: Set<String>? = null,
    ): List<Pair<Long, Long>> {
        val taken = HashSet<Long>()
        rows.filter { it.paired }.forEach { taken.add(it.id) }
        val usable = rows.filter { !it.paired && !it.excluded && (knownAccounts == null || it.accountKey in knownAccounts) }
        val credits = usable.filter { it.direction == IrDirection.CREDIT }.sortedWith(compareBy({ it.occurredAt }, { it.id }))
        val out = ArrayList<Pair<Long, Long>>()
        for (debit in usable.filter { it.direction == IrDirection.DEBIT }.sortedWith(compareBy({ it.occurredAt }, { it.id }))) {
            if (debit.id in taken) continue
            val match =
                credits.firstOrNull {
                    it.id !in taken &&
                        it.accountKey != debit.accountKey &&
                        it.amountRial == debit.amountRial &&
                        it.occurredAt >= debit.occurredAt &&
                        it.occurredAt <= debit.occurredAt + WINDOW_MS
                } ?: continue
            taken.add(debit.id)
            taken.add(match.id)
            out.add(debit.id to match.id)
        }
        return out
    }
}
