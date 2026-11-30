package app.jubudu.domain.irfinance

import app.jubudu.domain.iranrules.SpamOverride
import app.jubudu.domain.model.CategorizationResult
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.SubCategory

/** Pure helpers of the Iranian finance integration (finance-port-spec 4.3 steps 3 and 5). */
object IrFinanceCategory {
    /**
     * The category lift: a Ledger message becomes Important / Transaction, a balance-only one Important / Bank alert,
     * unless the conversation is set to "always spam". An Authorisation keeps what the code path decided.
     */
    fun lift(
        result: CategorizationResult,
        finance: IrFinanceResult?,
        override: SpamOverride?,
    ): CategorizationResult {
        if (override == SpamOverride.ALWAYS) return result
        return when (finance) {
            is IrFinanceResult.Ledger -> result.copy(category = Category.IMPORTANT, subCategory = SubCategory.TRANSACTION)
            is IrFinanceResult.BalanceOnly -> result.copy(category = Category.IMPORTANT, subCategory = SubCategory.BANK_ALERT)
            else -> result
        }
    }

    /** The `extractedDataJson` keys of a result as plain values (amounts in ASCII Rial), spec 4.3 step 5. */
    fun extractedKeys(
        finance: IrFinanceResult,
        pack: IrFinancePack?,
    ): Map<String, String> {
        fun name(bank: String) = pack?.displayName(bank) ?: bank
        val out = LinkedHashMap<String, String>()
        when (finance) {
            is IrFinanceResult.Ledger -> {
                out["amount"] = finance.amountRial.toString()
                out["type"] = if (finance.direction == IrDirection.DEBIT) "debit" else "credit"
                finance.balanceRial?.let { out["balance"] = it.toString() }
                out["currency"] = IRR
                finance.account.tail.takeIf { it.isNotEmpty() }?.let { out["account_last4"] = it }
                out["bank"] = name(finance.bank)
                out["kind"] = finance.kind
            }

            is IrFinanceResult.BalanceOnly -> {
                out["balance"] = finance.balanceRial.toString()
                out["currency"] = IRR
                finance.account.tail.takeIf { it.isNotEmpty() }?.let { out["account_last4"] = it }
                out["bank"] = name(finance.bank)
            }

            is IrFinanceResult.Authorisation -> {
                out["requested_amount"] = finance.amountRial.toString()
                out["currency"] = IRR
                out["bank"] = name(finance.bank)
                finance.merchant?.let { out["merchant"] = it }
            }

            is IrFinanceResult.NotFinance -> {}
        }
        return out
    }

    const val IRR = "IRR"
}
