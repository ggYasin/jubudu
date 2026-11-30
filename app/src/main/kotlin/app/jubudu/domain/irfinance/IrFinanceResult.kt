package app.jubudu.domain.irfinance

/** Direction of a ledger entry. */
enum class IrDirection { DEBIT, CREDIT }

/** How sure the extractor is: a data-file template matched, or the generic procedure found the fields. */
enum class IrConfidence { TEMPLATE, GENERIC }

/** What one bank message means (finance-port-spec 2). Pure value types; `ruleId` is `fin:<bank>:<template id>` or `fin:generic`. */
sealed interface IrFinanceResult {
    /** A transaction. [account] is the bank's `main` account when the message names none. */
    data class Ledger(
        val bank: String,
        val ruleId: String,
        val direction: IrDirection,
        val amountRial: Long,
        val balanceRial: Long?,
        val account: IrAccount,
        val occurredAt: Long,
        val timeSource: TimeSource,
        val kind: String,
        val opText: String?,
        val counterparty: String?,
        val confidence: IrConfidence,
        /** True when the sender was not a known id and the bank was recognised by the message header only. */
        val unverifiedSender: Boolean = false,
    ) : IrFinanceResult

    /** A balance without a movement. */
    data class BalanceOnly(
        val bank: String,
        val ruleId: String,
        val balanceRial: Long,
        val account: IrAccount,
        val at: Long,
        val confidence: IrConfidence,
    ) : IrFinanceResult

    /** A dynamic password or transfer ticket with an amount: never a transaction, input of the merchant join only. */
    data class Authorisation(
        val bank: String,
        val ruleId: String,
        val kind: String,
        val amountRial: Long,
        val merchant: String?,
        /** The destination card as the key part (`000000*0000`), or null. */
        val counterpartyCard: String?,
        val at: Long,
    ) : IrFinanceResult

    /** Nothing to derive. [reason] is a short code: `code`, `login`, `marketing`, `guard:<word>`, `no-amount`, `sender`, ... */
    data class NotFinance(
        val bank: String?,
        val ruleId: String?,
        val reason: String,
    ) : IrFinanceResult
}
