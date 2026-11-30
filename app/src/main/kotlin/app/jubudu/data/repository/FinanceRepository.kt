package app.jubudu.data.repository

import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.ReminderEntity
import app.jubudu.data.db.TransactionEntity
import kotlinx.coroutines.flow.Flow

/** Access to extracted finance data: transactions, accounts and reminders. */
interface FinanceRepository {
    fun observeTransactions(): Flow<List<TransactionEntity>>

    /** Newest [limit] transactions - backs the growing "load more" list. */
    fun observeLatestTransactions(limit: Int): Flow<List<TransactionEntity>>

    /** Transactions of ONE account, identified by last-4 AND bank - never the number alone. */
    fun observeTransactionsByAccount(
        accountNumber: String,
        bankName: String,
    ): Flow<List<TransactionEntity>>

    /** Newest [limit] transactions for one account - account-detail "load more" list. */
    fun observeTransactionsByAccount(
        accountNumber: String,
        bankName: String,
        limit: Int,
    ): Flow<List<TransactionEntity>>

    /** The most recent transaction for an account/card - the message behind its latest update. */
    suspend fun latestTransactionForAccount(
        accountNumber: String,
        bankName: String,
    ): TransactionEntity?

    fun observeAccounts(): Flow<List<AccountEntity>>

    fun observeReminders(): Flow<List<ReminderEntity>>

    /** Actionable alerts under the age policy in [ReminderBucketing]; [nowMs] = start-of-today cutoff. */
    fun observeUpcomingReminders(nowMs: Long): Flow<List<ReminderEntity>>

    /** The "Older alerts" section: dismissed + expired entries, newest first. */
    fun observePastReminders(nowMs: Long): Flow<List<ReminderEntity>>

    /**
     * Flags the reminder (and every duplicate sharing its identity) as
     * dismissed - it moves to Older instead of being deleted.
     */
    suspend fun dismissReminder(
        reminderId: Long,
        dismissedAt: Long,
    )

    /** Un-dismisses the reminder group - the card returns to the active list (if still in window). */
    suspend fun restoreReminder(reminderId: Long)

    /** Permanently deletes the reminder group (the Older section's delete action). */
    suspend fun deleteReminderForever(reminderId: Long)

    /**
     * Permanently deletes EVERY row currently in the Older bucket at [nowMs]
     * (the bulk "clear older" affordance). Never runs automatically - Older
     * is otherwise a complete archive. @return deleted row count.
     */
    suspend fun clearOlderReminders(nowMs: Long): Int

    suspend fun addNote(
        transactionId: Long,
        note: String?,
    )

    /** Applies a user correction to an Iranian finance row (spec 4.4); a no-op where corrections are not available. */
    suspend fun correctTransaction(
        transactionId: Long,
        correction: FinanceCorrection,
    ) {}

    /** Names an account ("Salary"); null or blank clears the name. */
    suspend fun setAccountNickname(
        accountId: Long,
        nickname: String?,
    ) {}
}
