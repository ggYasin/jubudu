package app.jubudu.data.repository

import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.FinanceOverrideEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.db.TransactionFlags
import app.jubudu.domain.irfinance.IrConfidence
import app.jubudu.domain.irfinance.IrDirection
import app.jubudu.domain.irfinance.IrFinanceExtractor
import app.jubudu.domain.irfinance.IrFinanceResult
import app.jubudu.domain.irfinance.JoinAuthorisation
import app.jubudu.domain.irfinance.JoinDebit
import app.jubudu.domain.irfinance.JoinSettings
import app.jubudu.domain.irfinance.MerchantJoin
import app.jubudu.domain.irfinance.MerchantJoinResult
import app.jubudu.domain.irfinance.OwnTransferPairing
import app.jubudu.domain.irfinance.PairingRow
import app.jubudu.domain.irfinance.TimeSource
import app.jubudu.domain.model.AccountType
import app.jubudu.domain.model.MerchantCategory
import app.jubudu.domain.model.TransactionType
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Writes the Iranian finance rows (finance-port-spec 4.3 step 4): account upsert, transaction insert, the merchant join
 * with its late fix-up, own-transfer pairing and the user's overrides. Runs inside the caller's database transaction.
 * The host's duplicate and account resolution are not used for these rows.
 */
/** The message an Iranian finance result was read from, for the database-assisted recoveries of [IrFinancePersistence]. */
internal class IrSource(
    val messageId: Long,
    val sender: String,
    val body: String,
)

internal class IrFinancePersistence(
    private val database: JubuduDatabase,
    private val json: Json,
) {
    private val accountDao get() = database.accountDao()
    private val transactionDao get() = database.transactionDao()
    private val messageDao get() = database.messageDao()
    private val overrideDao get() = database.financeOverrideDao()

    suspend fun persist(
        messageId: Long,
        receivedAt: Long,
        finance0: IrFinanceResult,
        extractor: IrFinanceExtractor,
        previous: TransactionEntity?,
        preservedNote: String?,
        touched: MutableSet<Long>?,
        source: IrSource? = null,
    ) {
        val finance =
            if (source != null && finance0 is IrFinanceResult.NotFinance) {
                recover(finance0, receivedAt, extractor, source)
            } else {
                finance0
            }
        when (finance) {
            is IrFinanceResult.Ledger -> ledger(messageId, receivedAt, finance, extractor, previous, preservedNote, touched)
            is IrFinanceResult.BalanceOnly -> balanceOnly(finance, extractor, touched)
            is IrFinanceResult.Authorisation -> lateFixUp(messageId, finance, extractor)
            is IrFinanceResult.NotFinance -> Unit
        }
    }

    /**
     * A message the plain extraction dropped may still be readable with database help: a generic row without a
     * direction word (spec 2.6 step 7: the account's last known balance), or the second half of a split message
     * (spec 2.7: the previous row of the same sender within 120 s).
     */
    private suspend fun recover(
        dropped: IrFinanceResult.NotFinance,
        receivedAt: Long,
        extractor: IrFinanceExtractor,
        source: IrSource,
    ): IrFinanceResult {
        var result: IrFinanceResult = dropped
        val bank = dropped.bank
        if (bank != null && dropped.reason == "direction") {
            val balances =
                accountDao
                    .findByBank(extractor.pack.displayName(bank))
                    .associate { it.accountNumber to it.lastKnownBalance?.toLong() }
            result = extractor.extract(source.sender, source.body, receivedAt) { balances[it.part] }
        }
        if (result is IrFinanceResult.NotFinance && (source.body.startsWith("\n") || source.body.startsWith("\r"))) {
            val first =
                messageDao
                    .incomingBetween(receivedAt - SPLIT_WINDOW_MS, receivedAt)
                    .lastOrNull { it.id != source.messageId && it.sender == source.sender }
            if (first != null && extractor.extract(first.sender, first.body, first.timestamp) is IrFinanceResult.NotFinance) {
                val joined = extractor.extractSplit(source.sender, first.body, first.timestamp, source.body, receivedAt)
                if (joined is IrFinanceResult.Ledger) result = joined
            }
        }
        return if (result is IrFinanceResult.Ledger || result is IrFinanceResult.BalanceOnly) result else dropped
    }

    private suspend fun upsertAccount(
        part: String,
        bankName: String,
        balance: Long?,
        at: Long,
    ): Long {
        val existing = accountDao.find(part, bankName)
        if (existing == null) {
            return accountDao.insert(
                AccountEntity(
                    accountNumber = part,
                    bankName = bankName,
                    type = AccountType.SAVINGS,
                    currency = CURRENCY,
                    lastKnownBalance = balance?.toDouble(),
                    lastUpdated = at,
                ),
            )
        }
        if (balance != null && at >= existing.lastUpdated) {
            accountDao.update(existing.copy(currency = CURRENCY, lastKnownBalance = balance.toDouble(), lastUpdated = at))
        }
        return existing.id
    }

    private suspend fun balanceOnly(
        f: IrFinanceResult.BalanceOnly,
        extractor: IrFinanceExtractor,
        touched: MutableSet<Long>?,
    ) {
        val id = upsertAccount(f.account.part, extractor.pack.displayName(f.bank), f.balanceRial, f.at)
        touched?.add(id)
    }

    private suspend fun ledger(
        messageId: Long,
        receivedAt: Long,
        f: IrFinanceResult.Ledger,
        extractor: IrFinanceExtractor,
        previous: TransactionEntity?,
        preservedNote: String?,
        touched: MutableSet<Long>?,
    ) {
        if (overrideDao.get(messageId)?.notFinance == true) return
        val bankName = extractor.pack.displayName(f.bank)
        val type = if (f.direction == IrDirection.DEBIT) TransactionType.DEBIT else TransactionType.CREDIT
        val amount = f.amountRial.toDouble()
        val duplicate =
            transactionDao
                .findIranNearby(bankName, f.account.part, type, amount, messageId, f.occurredAt - DUPLICATE_MS, f.occurredAt + DUPLICATE_MS)
                .any { it.balance == f.balanceRial?.toDouble() }
        if (duplicate) return
        val accountId = upsertAccount(f.account.part, bankName, f.balanceRial, f.occurredAt)
        touched?.add(accountId)
        var flags = 0
        if (f.unverifiedSender) flags = flags or TransactionFlags.SENDER_UNVERIFIED
        if (f.timeSource == TimeSource.RECEIVED) flags = flags or TransactionFlags.TIME_FROM_RECEIVE
        if (f.confidence == IrConfidence.GENERIC) flags = flags or TransactionFlags.GENERIC_PARSE
        var row =
            TransactionEntity(
                amount = amount,
                currency = CURRENCY,
                type = type,
                merchantName = f.counterparty,
                accountNumber = f.account.part,
                bankName = bankName,
                accountId = accountId,
                timestamp = f.occurredAt,
                balance = f.balanceRial?.toDouble(),
                category = MerchantCategory.OTHER,
                rawSmsId = messageId,
                note = preservedNote,
                kind = f.kind,
                ruleId = f.ruleId,
                flags = flags,
            )
        row = row.copy(id = transactionDao.insert(row))
        if (type == TransactionType.DEBIT) {
            val found = joinForDebit(row, receivedAt, extractor)
            val sourceId = previous?.merchantSourceSmsId
            if (found != null) {
                row = applyJoin(row, found, extractor)
            } else if (previous != null && sourceId != null && messageDao.getById(sourceId) == null) {
                row = keepPreviousMerchant(row, previous)
            }
        }
        pairAround(row)
        applyOverrides(row.id)
    }

    /** The dynamic password the old row was matched to is gone: keep the merchant it gave (spec 4.6). */
    private suspend fun keepPreviousMerchant(
        row: TransactionEntity,
        previous: TransactionEntity,
    ): TransactionEntity {
        val flags = row.flags or (previous.flags and TransactionFlags.MERCHANT_UNCERTAIN)
        val kept = row.copy(merchantName = previous.merchantName, merchantSourceSmsId = previous.merchantSourceSmsId, flags = flags)
        transactionDao.update(kept)
        return kept
    }

    // region merchant join

    private suspend fun authorisationsAround(
        receivedAt: Long,
        extractor: IrFinanceExtractor,
    ): List<JoinAuthorisation> =
        messageDao.incomingBetween(receivedAt - CANDIDATES_BEFORE_MS, receivedAt + CANDIDATES_AFTER_MS).mapNotNull { m ->
            val a = extractor.extract(m.sender, m.body, m.timestamp) as? IrFinanceResult.Authorisation ?: return@mapNotNull null
            JoinAuthorisation(m.id, a.bank, a.kind, a.amountRial, a.merchant, a.counterpartyCard, a.at)
        }

    private fun settingsOf(
        extractor: IrFinanceExtractor,
        bank: String,
    ): JoinSettings = extractor.pack.bankByKey(bank)?.let { JoinSettings.of(it.data) } ?: JoinSettings()

    private fun bankKeyOf(
        row: TransactionEntity,
        extractor: IrFinanceExtractor,
    ): String? {
        val fromRule = row.ruleId?.removePrefix("fin:")?.substringBefore(':')
        if (fromRule != null && fromRule != "generic") return fromRule
        val banks = extractor.pack.banks
        return banks.firstOrNull { it.data.name == row.bankName }?.key
    }

    private fun joinDebit(
        row: TransactionEntity,
        extractor: IrFinanceExtractor,
    ): JoinDebit? {
        val bank = bankKeyOf(row, extractor) ?: return null
        return JoinDebit(row.id, bank, row.amount.toLong(), row.timestamp, row.kind ?: "unknown")
    }

    private suspend fun joinForDebit(
        row: TransactionEntity,
        receivedAt: Long,
        extractor: IrFinanceExtractor,
    ): MerchantJoinResult? {
        val debit = joinDebit(row, extractor) ?: return null
        val candidates = authorisationsAround(receivedAt, extractor)
        if (candidates.isEmpty()) return null
        val used = transactionDao.usedMerchantSources(candidates.map { it.id }).toSet()
        val competing =
            transactionDao
                .unjoinedDebits(
                    row.bankName,
                    debit.occurredAt - MerchantJoin.WINDOW_AFTER_MS,
                    debit.occurredAt + MerchantJoin.WINDOW_BEFORE_MS,
                )
                .mapNotNull { joinDebit(it, extractor) }
        return MerchantJoin.join(debit, candidates, used, settingsOf(extractor, debit.bank), competing)
    }

    private suspend fun lateFixUp(
        messageId: Long,
        f: IrFinanceResult.Authorisation,
        extractor: IrFinanceExtractor,
    ) {
        val bankName = extractor.pack.displayName(f.bank)
        val auth = JoinAuthorisation(messageId, f.bank, f.kind, f.amountRial, f.merchant, f.counterpartyCard, f.at)
        val rows = transactionDao.unjoinedDebits(bankName, f.at - MerchantJoin.WINDOW_AFTER_MS, f.at + MerchantJoin.WINDOW_BEFORE_MS)
        if (rows.isEmpty()) return
        val byId = rows.associateBy { it.id }
        val debits = rows.mapNotNull { joinDebit(it, extractor) }
        // Oldest debit first; the first one that now takes this record wins (spec 3.2).
        for (debit in debits.sortedBy { it.occurredAt }) {
            val receivedAt = messageDao.getById(byId.getValue(debit.id).rawSmsId)?.timestamp ?: debit.occurredAt
            val candidates = (authorisationsAround(receivedAt, extractor) + auth).distinctBy { it.id }
            val used = transactionDao.usedMerchantSources(candidates.map { it.id }).toSet()
            val result = MerchantJoin.join(debit, candidates, used, settingsOf(extractor, debit.bank), debits)
            if (result != null && result.authorisationId == messageId) {
                val updated = applyJoin(byId.getValue(debit.id), result, extractor)
                applyOverrides(updated.id)
                return
            }
        }
    }

    private suspend fun applyJoin(
        row: TransactionEntity,
        r: MerchantJoinResult,
        extractor: IrFinanceExtractor,
    ): TransactionEntity {
        val name = r.merchantName ?: r.counterparty
        val category =
            r.merchantName
                ?.let { extractor.pack.merchantCategory(it) }
                ?.let { categoryOf(it) }
                ?: row.category
        val uncertain = TransactionFlags.MERCHANT_UNCERTAIN
        val flags = if (r.uncertain) row.flags or uncertain else row.flags and uncertain.inv()
        val updated = row.copy(merchantName = name, merchantSourceSmsId = r.authorisationId, category = category, flags = flags)
        transactionDao.update(updated)
        writeMerchantToMessage(row.rawSmsId, name)
        return updated
    }

    private suspend fun writeMerchantToMessage(
        messageId: Long,
        merchant: String?,
    ) {
        val message = messageDao.getById(messageId) ?: return
        val serializer = MapSerializer(String.serializer(), String.serializer())
        val old = message.extractedDataJson?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
        val map = LinkedHashMap(old.orEmpty())
        if (merchant == null) map.remove("merchant") else map["merchant"] = merchant
        messageDao.setExtractedData(messageId, if (map.isEmpty()) null else json.encodeToString(serializer, map))
    }

    // endregion

    // region pairing and overrides

    private suspend fun pairAround(row: TransactionEntity) {
        val near = transactionDao.iranBetween(row.timestamp - OwnTransferPairing.WINDOW_MS, row.timestamp + OwnTransferPairing.WINDOW_MS)
        if (near.size < 2) return
        val overrides = near.associate { it.rawSmsId to overrideDao.get(it.rawSmsId) }
        val rows =
            near.map {
                PairingRow(
                    id = it.id,
                    accountKey = it.bankName + ":" + it.accountNumber,
                    direction = if (it.type == TransactionType.DEBIT) IrDirection.DEBIT else IrDirection.CREDIT,
                    amountRial = it.amount.toLong(),
                    occurredAt = it.timestamp,
                    paired = it.flags and TransactionFlags.OWN_TRANSFER != 0,
                    excluded = overrides[it.rawSmsId]?.ownTransfer == false,
                )
            }
        val byId = near.associateBy { it.id }
        for ((debitId, creditId) in OwnTransferPairing.pair(rows)) {
            for (id in listOf(debitId, creditId)) {
                val r = byId.getValue(id)
                transactionDao.update(r.copy(kind = OWN_TRANSFER_KIND, flags = r.flags or TransactionFlags.OWN_TRANSFER))
            }
        }
    }

    /** Re-applies the user's correction of [transactionId] (also called live by the correction actions). */
    suspend fun applyOverrides(transactionId: Long) {
        val row = transactionDao.findById(transactionId) ?: return
        val o = overrideDao.get(row.rawSmsId) ?: return
        transactionDao.update(withOverride(row, o))
    }

    // endregion

    companion object {
        const val CURRENCY = "IRR"
        const val OWN_TRANSFER_KIND = "own-transfer"
        private const val DUPLICATE_MS = 120_000L
        private const val SPLIT_WINDOW_MS = 120_000L
        private const val CANDIDATES_BEFORE_MS = 20L * 60 * 1000
        private const val CANDIDATES_AFTER_MS = 5L * 60 * 1000

        private fun categoryOf(name: String?): MerchantCategory? = MerchantCategory.entries.firstOrNull { it.name == name }

        /** The row with [o] applied: title, category, exclusion and own-transfer choice. Pure. */
        fun withOverride(
            row: TransactionEntity,
            o: FinanceOverrideEntity,
        ): TransactionEntity {
            var r = row
            o.title?.let { r = r.copy(merchantName = it) }
            categoryOf(o.category)?.let { r = r.copy(category = it) }
            o.excluded?.let { excluded ->
                val bit = TransactionFlags.USER_EXCLUDED
                r = r.copy(flags = if (excluded) r.flags or bit else r.flags and bit.inv())
            }
            o.ownTransfer?.let { own ->
                val bit = TransactionFlags.OWN_TRANSFER
                r =
                    if (own) {
                        r.copy(kind = OWN_TRANSFER_KIND, flags = r.flags or bit)
                    } else {
                        r.copy(kind = if (r.kind == OWN_TRANSFER_KIND) "other" else r.kind, flags = r.flags and bit.inv())
                    }
            }
            return r
        }
    }
}
