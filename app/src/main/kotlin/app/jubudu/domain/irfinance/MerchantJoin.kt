package app.jubudu.domain.irfinance

/** A debit to attribute (finance-port-spec 3.1): [occurredAt] is the bank time. */
data class JoinDebit(
    val id: Long,
    val bank: String,
    val amountRial: Long,
    val occurredAt: Long,
    val kind: String,
)

/** An authorisation record (dynamic password or ticket with an amount) stored by its source message id. */
data class JoinAuthorisation(
    val id: Long,
    val bank: String,
    val kind: String,
    val amountRial: Long,
    val merchant: String?,
    /** The destination card key part (`000000*0000`), or null. */
    val counterpartyCard: String?,
    val occurredAt: Long,
)

/** Per-bank join settings from the bank file (`feecap`, `#! join` lines). */
data class JoinSettings(
    val feeCapRial: Long = DEFAULT_FEE_CAP,
    val purchaseDebitKinds: Set<String> = emptySet(),
    val transferDebitKinds: Set<String> = emptySet(),
) {
    companion object {
        const val DEFAULT_FEE_CAP = 100_000L

        fun of(bank: IrBankData): JoinSettings =
            JoinSettings(
                feeCapRial = bank.feecap.takeIf { it > 0 } ?: DEFAULT_FEE_CAP,
                purchaseDebitKinds = bank.join["purchase"].orEmpty().toSet(),
                transferDebitKinds = bank.join["transfer"].orEmpty().toSet(),
            )
    }
}

/** The merchant found for a debit. [counterparty] is the display form `card ••<last4>` of a transfer destination. */
data class MerchantJoinResult(
    val authorisationId: Long,
    val merchantName: String?,
    val counterparty: String?,
    val uncertain: Boolean,
)

/**
 * The dynamic-password join (finance-port-spec 3.1, 3.2) as pure functions over value lists; the repository queries
 * of 3.2 only feed it. Credits are never joined, so callers pass debits only.
 */
object MerchantJoin {
    const val WINDOW_BEFORE_MS = 15L * 60 * 1000
    const val WINDOW_AFTER_MS = 2L * 60 * 1000
    const val MERCHANT_MAX = 40

    private val TRANSFER_KINDS = setOf("card-transfer", "topup", "paya", "instant-transfer", "satna")
    private const val ANY_KIND = "unknown"

    /**
     * The best authorisation for [debit] among [candidates], skipping those in [usedIds] (exclusivity: one debit per
     * record), or null. Exact amount first, then the latest record; different merchants among the final candidates set
     * [MerchantJoinResult.uncertain].
     */
    fun join(
        debit: JoinDebit,
        candidates: List<JoinAuthorisation>,
        usedIds: Set<Long>,
        settings: JoinSettings,
        competing: List<JoinDebit> = emptyList(),
    ): MerchantJoinResult? {
        val fits =
            candidates.filter {
                it.bank == debit.bank && it.id !in usedIds && inWindow(debit, it) &&
                    amountFits(debit, it, settings) && kindFits(debit, it, settings)
            }
        if (fits.isEmpty()) return null
        val exact = fits.filter { it.amountRial == debit.amountRial }
        val pool = exact.ifEmpty { fits }
        // Another unjoined debit competes for the same records (spec 3.2: oldest first, exclusivity): the earliest
        // unmatched record goes to this debit; a lone debit takes the latest (the user re-requested a code).
        val contested =
            competing.any { c ->
                c.id != debit.id && c.bank == debit.bank &&
                    pool.any { inWindow(c, it) && amountFits(c, it, settings) && kindFits(c, it, settings) }
            }
        val order = compareBy<JoinAuthorisation> { it.occurredAt }.thenBy { it.id }
        val best = if (contested) pool.minWith(order) else pool.maxWith(order)
        val names = pool.map { identity(it) }.distinct()
        return MerchantJoinResult(
            authorisationId = best.id,
            merchantName = best.merchant?.let { it.trim().take(MERCHANT_MAX).ifEmpty { null } },
            counterparty = best.counterpartyCard?.let { cardText(it) },
            uncertain = names.size > 1,
        )
    }

    /**
     * Late fix-up (3.2): a new authorisation arrived; the first debit (oldest first) without a source that now takes it
     * when the join is re-applied from its side. [candidatesFor] gives the authorisations to consider for a debit
     * (including [auth]). Returns the debit id with its result, or null.
     */
    fun lateFixUp(
        auth: JoinAuthorisation,
        debits: List<JoinDebit>,
        candidatesFor: (JoinDebit) -> List<JoinAuthorisation>,
        usedIds: Set<Long>,
        settings: JoinSettings,
    ): Pair<Long, MerchantJoinResult>? {
        for (debit in debits.sortedBy { it.occurredAt }) {
            val result = join(debit, candidatesFor(debit), usedIds, settings, debits)
            if (result != null && result.authorisationId == auth.id) return debit.id to result
        }
        return null
    }

    fun cardText(part: String): String = "card ••" + part.filter { it in '0'..'9' }.takeLast(4)

    private fun identity(a: JoinAuthorisation): String = a.merchant?.trim().orEmpty() + "|" + a.counterpartyCard.orEmpty()

    private fun inWindow(
        debit: JoinDebit,
        a: JoinAuthorisation,
    ): Boolean = a.occurredAt >= debit.occurredAt - WINDOW_BEFORE_MS && a.occurredAt <= debit.occurredAt + WINDOW_AFTER_MS

    private fun amountFits(
        debit: JoinDebit,
        a: JoinAuthorisation,
        settings: JoinSettings,
    ): Boolean =
        if (a.kind in TRANSFER_KINDS) {
            debit.amountRial >= a.amountRial && debit.amountRial <= a.amountRial + settings.feeCapRial
        } else {
            debit.amountRial == a.amountRial
        }

    private fun kindFits(
        debit: JoinDebit,
        a: JoinAuthorisation,
        settings: JoinSettings,
    ): Boolean {
        if (debit.kind == ANY_KIND) return true
        val allowed = if (a.kind in TRANSFER_KINDS) settings.transferDebitKinds else settings.purchaseDebitKinds
        return allowed.isEmpty() || debit.kind in allowed
    }
}
