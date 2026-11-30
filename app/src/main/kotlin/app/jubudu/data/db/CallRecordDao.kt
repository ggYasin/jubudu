package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface CallRecordDao {
    @Insert
    suspend fun insertAll(rows: List<CallRecordEntity>)

    @Query("DELETE FROM call_records WHERE sourceMessageId = :messageId")
    suspend fun deleteForSource(messageId: Long)

    @Query("SELECT * FROM call_records WHERE sourceMessageId = :messageId ORDER BY callTime")
    suspend fun forSource(messageId: Long): List<CallRecordEntity>

    @Query("SELECT COUNT(*) FROM call_records")
    suspend fun count(): Int

    /**
     * The missed-call rows of the conversation [threadId]: records whose caller key is one of [keys] (the thread's own
     * sender keys), from a notice that lives in ANOTHER thread (a notice from the caller itself is already a message
     * there) and is not deleted.
     */
    @Query(
        "SELECT c.* FROM call_records c JOIN messages m ON m.id = c.sourceMessageId " +
            "WHERE c.callerKey IN (:keys) AND m.threadId != :threadId AND m.deletedAt IS NULL ORDER BY c.callTime",
    )
    suspend fun rowsForThread(
        threadId: Long,
        keys: List<String>,
    ): List<CallRecordEntity>

    @Query("SELECT DISTINCT normalizedSender FROM messages WHERE threadId = :threadId AND deletedAt IS NULL")
    suspend fun senderKeysOfThread(threadId: Long): List<String>

    /** A thread other than [excludeThreadId] that already holds messages from [callerKey], or null. */
    @Query(
        "SELECT threadId FROM messages WHERE normalizedSender = :callerKey AND threadId != :excludeThreadId " +
            "AND deletedAt IS NULL LIMIT 1",
    )
    suspend fun existingThreadFor(
        callerKey: String,
        excludeThreadId: Long,
    ): Long?
}
