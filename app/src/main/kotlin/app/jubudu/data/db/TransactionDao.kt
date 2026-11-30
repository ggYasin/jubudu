package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import app.jubudu.domain.model.TransactionType
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    /** Newest transactions bounded by [limit] - backs the growing "load more" page. */
    @Query("SELECT * FROM transactions ORDER BY timestamp DESC LIMIT :limit")
    fun observeLatest(limit: Int): Flow<List<TransactionEntity>>

    /**
     * Transactions belonging to ONE account: linked by [TransactionEntity.accountId],
     * with an exact (accountNumber, bankName) fallback for unlinked legacy
     * rows. Never matched on the last-4 alone - the same tail can exist at
     * several banks.
     */
    @Query(
        """
        SELECT t.* FROM transactions t
        WHERE t.accountId = (
            SELECT a.id FROM accounts a
            WHERE a.accountNumber = :accountNumber AND a.bankName = :bankName LIMIT 1
        )
        OR (t.accountId IS NULL AND t.accountNumber = :accountNumber AND t.bankName = :bankName)
        ORDER BY t.timestamp DESC
        """,
    )
    fun observeByAccount(
        accountNumber: String,
        bankName: String,
    ): Flow<List<TransactionEntity>>

    /** Newest transactions for one account bounded by [limit] - account-detail "load more" page. */
    @Query(
        """
        SELECT t.* FROM transactions t
        WHERE t.accountId = (
            SELECT a.id FROM accounts a
            WHERE a.accountNumber = :accountNumber AND a.bankName = :bankName LIMIT 1
        )
        OR (t.accountId IS NULL AND t.accountNumber = :accountNumber AND t.bankName = :bankName)
        ORDER BY t.timestamp DESC LIMIT :limit
        """,
    )
    fun observeByAccountLimited(
        accountNumber: String,
        bankName: String,
        limit: Int,
    ): Flow<List<TransactionEntity>>

    /** Most recent transaction for an account - the message behind the latest balance update. */
    @Query(
        """
        SELECT t.* FROM transactions t
        WHERE t.accountId = (
            SELECT a.id FROM accounts a
            WHERE a.accountNumber = :accountNumber AND a.bankName = :bankName LIMIT 1
        )
        OR (t.accountId IS NULL AND t.accountNumber = :accountNumber AND t.bankName = :bankName)
        ORDER BY t.timestamp DESC LIMIT 1
        """,
    )
    suspend fun latestForAccount(
        accountNumber: String,
        bankName: String,
    ): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE rawSmsId = :rawSmsId LIMIT 1")
    suspend fun findByRawSmsId(rawSmsId: Long): TransactionEntity?

    /**
     * Duplicate candidates by transaction reference (tier 1): rows whose
     * reference matches case-insensitively on the same account last-4, at
     * ANY time distance. Callers re-check the pair with
     * [app.jubudu.data.repository.TransactionDeduplication] - this only
     * narrows the scan.
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE referenceNumber IS NOT NULL
          AND referenceNumber = :normalizedReference COLLATE NOCASE
          AND accountNumber = :accountNumber
        """,
    )
    suspend fun findByReference(
        normalizedReference: String,
        accountNumber: String,
    ): List<TransactionEntity>

    /**
     * Duplicate candidates by proximity (tiers 2/2b): same amount, type and
     * last-4 inside a timestamp window - the BANK is deliberately not
     * filtered here, so cross-bank echo candidates surface too. Callers
     * re-check each pair against the dedup guards (tier 2 requires equal
     * banks; tier 2b requires different ones plus its vetoes).
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE amount = :amount AND type = :type
          AND accountNumber = :accountNumber
          AND timestamp BETWEEN :fromTs AND :toTs
        """,
    )
    suspend fun findNearby(
        amount: Double,
        type: TransactionType,
        accountNumber: String,
        fromTs: Long,
        toTs: Long,
    ): List<TransactionEntity>

    /**
     * How many OTHER transactions are attributed to this (bank, last-4) -
     * the "real account relationship" evidence used to pick the surviving
     * bank of a cross-bank echo pair and to veto ref-less cross-bank merges
     * when BOTH banks genuinely hold the tail.
     */
    @Query(
        """
        SELECT COUNT(*) FROM transactions
        WHERE bankName = :bankName AND accountNumber = :accountNumber AND id != :excludeId
        """,
    )
    suspend fun countByBankAndTail(
        bankName: String,
        accountNumber: String,
        excludeId: Long,
    ): Int

    /** Transactions still linked to [accountId], excluding [excludeId] - orphan check. */
    @Query("SELECT COUNT(*) FROM transactions WHERE accountId = :accountId AND id != :excludeId")
    suspend fun countByAccountId(
        accountId: Long,
        excludeId: Long,
    ): Int

    @Update
    suspend fun update(transaction: TransactionEntity)

    @Query("SELECT * FROM transactions ORDER BY id ASC")
    suspend fun getAll(): List<TransactionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(transaction: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(transactions: List<TransactionEntity>)

    @Query("UPDATE transactions SET note = :note WHERE id = :transactionId")
    suspend fun setNote(
        transactionId: Long,
        note: String?,
    )

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun findById(id: Long): TransactionEntity?

    /** Iranian duplicate guard (spec 4.3.4): same bank, account key, direction and amount near [fromTs]..[toTs]. */
    @Query(
        """
        SELECT * FROM transactions
        WHERE ruleId IS NOT NULL AND bankName = :bankName AND accountNumber = :accountNumber
          AND type = :type AND amount = :amount AND rawSmsId != :excludeRawSmsId
          AND timestamp BETWEEN :fromTs AND :toTs
        """,
    )
    suspend fun findIranNearby(
        bankName: String,
        accountNumber: String,
        type: TransactionType,
        amount: Double,
        excludeRawSmsId: Long,
        fromTs: Long,
        toTs: Long,
    ): List<TransactionEntity>

    /** Iranian ledger rows in a time window (own-transfer pairing looks both ways). */
    @Query("SELECT * FROM transactions WHERE ruleId LIKE 'fin:%' AND timestamp BETWEEN :fromTs AND :toTs ORDER BY timestamp, id")
    suspend fun iranBetween(
        fromTs: Long,
        toTs: Long,
    ): List<TransactionEntity>

    /** Debits of a bank still without a merchant source, bank-time window (late fix-up, spec 3.2). */
    @Query(
        """
        SELECT * FROM transactions
        WHERE ruleId LIKE 'fin:%' AND bankName = :bankName AND type = 'DEBIT' AND merchantSourceSmsId IS NULL
          AND timestamp BETWEEN :fromTs AND :toTs ORDER BY timestamp, id
        """,
    )
    suspend fun unjoinedDebits(
        bankName: String,
        fromTs: Long,
        toTs: Long,
    ): List<TransactionEntity>

    /** Which of [ids] already serve as a merchant source (join exclusivity). */
    @Query("SELECT merchantSourceSmsId FROM transactions WHERE merchantSourceSmsId IN (:ids)")
    suspend fun usedMerchantSources(ids: List<Long>): List<Long>

    @Query("DELETE FROM transactions WHERE rawSmsId = :rawSmsId")
    suspend fun deleteByRawSmsId(rawSmsId: Long)

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()
}
