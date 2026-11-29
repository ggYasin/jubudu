package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Query

/** A text message reduced to what duplicate detection needs. */
data class SmsIndexRow(
    val id: Long,
    val timestamp: Long,
    val sender: String,
    val body: String,
)

/** An MMS row reduced to what duplicate detection needs (attachment sizes come from [AttachmentDao]). */
data class MmsIndexRow(
    val id: Long,
    val timestamp: Long,
    val sender: String,
    val body: String,
    val isOutgoing: Boolean,
    val mmsTransactionId: String?,
    val mmsRecipients: String?,
)

/**
 * Queries of the backup restore. Reads page through the table by id; the only writes are
 * [applyExtras] (rows the restore itself has just inserted, by their ids) and [linkAppOnly] (the provider id of a
 * row that exists only in the app). Nothing here deletes a message.
 */
@Dao
interface RestoreDao {
    /** Existing text messages (not MMS, not scheduled), including binned ones, for duplicate detection. */
    @Query(
        """
        SELECT id, timestamp, sender, body FROM messages
        WHERE id > :afterId AND mmsStatus IS NULL AND (deliveryStatus IS NULL OR deliveryStatus != 'SCHEDULED')
        ORDER BY id LIMIT :limit
        """,
    )
    suspend fun smsIndexPage(
        afterId: Long,
        limit: Int,
    ): List<SmsIndexRow>

    /** Existing MMS, including binned ones. */
    @Query(
        """
        SELECT id, timestamp, sender, body, isOutgoing, mmsTransactionId, mmsRecipients FROM messages
        WHERE id > :afterId AND mmsStatus IS NOT NULL
        ORDER BY id LIMIT :limit
        """,
    )
    suspend fun mmsIndexPage(
        afterId: Long,
        limit: Int,
    ): List<MmsIndexRow>

    /** Messages with exactly this time, to find the row a data-file item belongs to. */
    @Query("SELECT id, timestamp, sender, body FROM messages WHERE timestamp = :timestamp")
    suspend fun messagesAtTimestamp(timestamp: Long): List<SmsIndexRow>

    /** Smallest stored `systemSmsId` (restored rows of a non-default phone count down below zero). */
    @Query("SELECT MIN(systemSmsId) FROM messages")
    suspend fun minSystemSmsId(): Long?

    @Query("SELECT MIN(systemMmsId) FROM messages")
    suspend fun minSystemMmsId(): Long?

    /** Smallest id in the tombstones: a synthetic id must not reuse an id a deleted app-only message left there. */
    @Query("SELECT MIN(systemSmsId) FROM provider_tombstones")
    suspend fun minTombstoneId(): Long?

    /** True when some text message exists only in the app (a negative provider id). */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE systemSmsId < 0 AND mmsStatus IS NULL)")
    suspend fun hasAppOnlySms(): Boolean

    @Query(
        """
        SELECT id, timestamp, sender, body FROM messages
        WHERE systemSmsId < 0 AND mmsStatus IS NULL AND timestamp BETWEEN :from AND :to
        """,
    )
    suspend fun appOnlySmsBetween(
        from: Long,
        to: Long,
    ): List<SmsIndexRow>

    /**
     * Gives an APP-ONLY row (negative id) the id of the phone-store row that is the same message. The only
     * update of an existing message in this file, and it changes that one column on that one kind of row.
     */
    @Query(
        """
        UPDATE messages SET systemSmsId = :providerId
        WHERE id = :id AND systemSmsId < 0
        AND NOT EXISTS (SELECT 1 FROM messages WHERE systemSmsId = :providerId)
        """,
    )
    suspend fun linkAppOnly(
        id: Long,
        providerId: Long,
    ): Int

    /**
     * Re-attaches what the side file carries to ONE just-inserted row. A null argument leaves the
     * column as it is. Never touches a row the restore did not insert (the caller passes its id).
     */
    @Query(
        """
        UPDATE messages SET
            category = COALESCE(:category, category),
            subCategory = COALESCE(:subCategory, subCategory),
            userCategory = COALESCE(:userCategory, userCategory),
            userCategoryAt = COALESCE(:userCategoryAt, userCategoryAt),
            isArchived = COALESCE(:archived, isArchived),
            isBlockedSender = COALESCE(:blocked, isBlockedSender),
            deletedAt = COALESCE(:deletedAt, deletedAt),
            subscriptionId = COALESCE(:subscriptionId, subscriptionId),
            sendFailureReason = COALESCE(:sendFailureReason, sendFailureReason),
            deliveredAt = COALESCE(:deliveredAt, deliveredAt),
            deliveryStatus = COALESCE(:deliveryStatus, deliveryStatus),
            mmsContentLocation = COALESCE(:mmsContentLocation, mmsContentLocation)
        WHERE id = :id
        """,
    )
    suspend fun applyExtras(
        id: Long,
        category: String?,
        subCategory: String?,
        userCategory: String?,
        userCategoryAt: Long?,
        archived: Boolean?,
        blocked: Boolean?,
        deletedAt: Long?,
        subscriptionId: Int?,
        sendFailureReason: String?,
        deliveredAt: Long?,
        deliveryStatus: String?,
        mmsContentLocation: String?,
    ): Int

    /** Live scheduled messages, for the duplicate check of restored schedules. */
    @Query("SELECT id, sender, body, scheduledAt FROM messages WHERE deliveryStatus = 'SCHEDULED' AND scheduledAt IS NOT NULL")
    suspend fun scheduledIndex(): List<ScheduledIndexRow>
}

data class ScheduledIndexRow(
    val id: Long,
    val sender: String,
    val body: String,
    val scheduledAt: Long,
)
