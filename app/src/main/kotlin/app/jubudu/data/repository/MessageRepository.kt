package app.jubudu.data.repository

import androidx.paging.PagingSource
import app.jubudu.data.db.CategoryUnreadCount
import app.jubudu.data.db.InboxThreadRow
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.ConversationSettings
import app.jubudu.domain.model.MessageSortOrder
import kotlinx.coroutines.flow.Flow

/** Metadata of one stored MMS attachment file, pending its Room row. */
data class MmsAttachmentDraft(
    val mimeType: String,
    val fileName: String,
    val sizeBytes: Long,
)

/** Outcome of a recycle-bin restore. */
data class BinRestoreResult(
    /** Rows made live again in the app database. */
    val restored: Int,
    /** Of [restored], how many were re-inserted into the system provider. */
    val reinserted: Int,
) {
    /** True when every restored row is back in the system provider too. */
    val fullyReinserted: Boolean get() = restored == reinserted
}

/** Access to messages: inbox observation, search, mutations and ingestion. */
interface MessageRepository {
    /** Latest message per thread, optionally filtered by category / unread state. */
    fun observeInbox(
        category: Category?,
        unreadOnly: Boolean,
    ): Flow<List<MessageEntity>>

    fun observeThread(threadId: Long): Flow<List<MessageEntity>>

    /** Paged variant of [observeInbox] for incremental list loading. */
    fun pagedInbox(
        category: Category?,
        unreadOnly: Boolean,
        /** Received (default) or sender's sent time - see [MessageSortOrder]. */
        sortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    ): PagingSource<Int, InboxThreadRow>

    // region drafts

    /** The thread's saved draft text, or null when it has none. */
    suspend fun draftFor(threadId: Long): String?

    /**
     * Saves [text] as the thread's draft; blank text deletes the draft
     * (sending, scheduling or clearing the compose field all clear it).
     */
    suspend fun saveDraft(
        threadId: Long,
        text: String,
    )

    // endregion

    // region pinned conversations

    /**
     * Pins or unpins the given threads. Pins are stored per normalized
     * sender (threads are derived, sender identity is stable), so a pin
     * survives message backup/restore and thread-id reassignment.
     */
    suspend fun setPinned(
        threadIds: List<Long>,
        pinned: Boolean,
    )

    /** How many of the given threads are currently pinned. */
    suspend fun pinnedCountInThreads(threadIds: List<Long>): Int

    // endregion

    /**
     * Paged thread messages, newest first (rendered reversed) under
     * [sortOrder]; [positionInThread] must be asked with the SAME order.
     */
    fun pagedThread(
        threadId: Long,
        sortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    ): PagingSource<Int, MessageEntity>

    /** Oldest message of the thread (stable carrier of the sender address). */
    suspend fun firstInThread(threadId: Long): MessageEntity?

    /** Thread ids matching the current inbox view, for select-all. */
    suspend fun inboxThreadIds(
        category: Category?,
        unreadOnly: Boolean,
    ): List<Long>

    suspend fun messageIdsInThread(threadId: Long): List<Long>

    /**
     * Index of [messageId] in the newest-first thread ordering under
     * [sortOrder] (0 when unknown) - the pager's initial key for a jump.
     */
    suspend fun positionInThread(
        threadId: Long,
        messageId: Long,
        sortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    ): Int

    /** Bodies of the given messages in chronological order (bulk copy). */
    suspend fun bodiesInOrder(ids: List<Long>): List<String>

    /**
     * The SIM of the newest message in the thread that recorded one (the
     * thread's natural sending SIM when the user never chose one). Default
     * null: implementations without SIM bookkeeping simply have no history.
     */
    suspend fun lastSubscriptionIdInThread(threadId: Long): Int? = null

    /** Every distinct SIM the stored corpus spans (drives bubble SIM tags). */
    suspend fun distinctSubscriptionIds(): List<Int> = emptyList()

    fun observeUnreadCounts(): Flow<List<CategoryUnreadCount>>

    /** Full-text search (token-prefix match); empty flow for unsearchable input. */
    fun search(query: String): Flow<List<MessageEntity>>

    /**
     * Paged full-text search with the category / date filters composed into
     * the SQL. [query] is raw user input - sanitized here; an unsearchable
     * query yields an empty page source.
     */
    fun pagedSearch(
        query: String,
        category: Category?,
        cutoffMs: Long?,
    ): PagingSource<Int, MessageEntity>

    /**
     * [pagedSearch] that additionally returns messages whose sender address
     * is in [senderAddresses] (resolved from contact / sender names before
     * the query). Merged in SQL: each message appears once even when both
     * its body and sender match. Default ignores the addresses.
     */
    fun pagedSearch(
        query: String,
        category: Category?,
        cutoffMs: Long?,
        senderAddresses: List<String>,
    ): PagingSource<Int, MessageEntity> = pagedSearch(query, category, cutoffMs)

    /** Every distinct sender address in the live corpus (search-by-name join). */
    suspend fun distinctSenders(): List<String> = emptyList()

    /** Latest message per archived thread, newest first. */
    fun observeArchived(): Flow<List<MessageEntity>>

    /** Thread ids of the archived view, for select-all. */
    suspend fun archivedThreadIds(): List<Long>

    suspend fun markRead(
        messageId: Long,
        read: Boolean = true,
    )

    suspend fun delete(messageId: Long)

    /** Batched delete; also removes the rows from the system SMS provider. */
    suspend fun deleteMessages(ids: List<Long>)

    /**
     * Hard-deletes [ids] like [deleteMessages] but NEVER touches the phone's
     * SMS store, whatever the delete guard says; the provider rows behind
     * the ids get tombstones so the import cannot bring them back. The
     * variant every AUTOMATIC path uses (bin purge, old-code clean-up);
     * only a delete the user performs by hand follows the guard.
     */
    suspend fun deleteMessagesKeepingProvider(ids: List<Long>) = deleteMessages(ids)

    /**
     * Automatic delete of [ids]: stage, then commit to the recycle bin when
     * [toBin] (else hard delete), never touching the phone's SMS store.
     * @return the number of messages affected.
     */
    suspend fun autoDeleteMessages(
        ids: List<Long>,
        toBin: Boolean,
    ): Int {
        deleteMessagesKeepingProvider(ids)
        return ids.size
    }

    /**
     * Manual "clear older codes": the OTP-category messages older than
     * [cutoffMs] go to the bin when [toBin], else a hard delete following
     * the delete guard (the user acts by hand). @return the number affected.
     */
    suspend fun clearOtpOlderThan(
        cutoffMs: Long,
        toBin: Boolean,
    ): Int = deleteOtpOlderThan(cutoffMs)

    /** Batched whole-thread delete; also removes rows from the system provider. */
    suspend fun deleteThreads(threadIds: List<Long>)

    // region undoable delete / recycle bin

    /**
     * Soft-deletes [ids]: the rows disappear from every read path
     * immediately and their notifications are cancelled, but the system-
     * provider deletion is DEFERRED until [commitStagedDelete] - so
     * [undoStagedDelete] can restore them without re-inserting provider
     * rows.
     *
     * @return the ids actually staged (already-deleted rows are skipped).
     */
    suspend fun stageDeleteMessages(ids: List<Long>): List<Long>

    /** Whole-thread variant of [stageDeleteMessages]; returns staged message ids. */
    suspend fun stageDeleteThreads(threadIds: List<Long>): List<Long>

    /** Reverts a staged deletion: rows are live again, provider untouched. */
    suspend fun undoStagedDelete(ids: List<Long>)

    /**
     * Commits a staged deletion: the deferred provider rows are deleted,
     * then the app rows are hard-deleted ([toBin] false) or left resting in
     * the recycle bin ([toBin] true).
     */
    suspend fun commitStagedDelete(
        ids: List<Long>,
        toBin: Boolean,
    )

    /** Commits every staged deletion that never committed (startup recovery). */
    suspend fun commitAllPendingDeletes(toBin: Boolean)

    /** Recycle-bin contents, most recently deleted first. */
    fun observeBin(): Flow<List<MessageEntity>>

    suspend fun binMessageIds(): List<Long>

    /**
     * Restores bin rows to the inbox and re-inserts them into the system
     * provider when possible (default SMS app only).
     */
    suspend fun restoreFromBin(ids: List<Long>): BinRestoreResult

    /** Hard-deletes bin rows - exactly what [deleteMessages] does today. */
    suspend fun deleteForever(ids: List<Long>)

    /**
     * Hard-deletes bin rows older than [cutoffMs] (the retention sweep),
     * through [deleteMessagesKeepingProvider]: the phone's own copy is never
     * deleted by an automatic purge. @return the number of purged messages.
     */
    suspend fun purgeExpiredBin(cutoffMs: Long): Int

    /** How many bin entries [purgeExpiredBin] would remove for [cutoffMs] (the confirmation count). */
    suspend fun countExpiredBin(cutoffMs: Long): Int

    // endregion

    /**
     * Number of messages categorized [Category.OTP] older than [cutoffMs]
     * (strict `<`). Counted first so the manual "Clear older OTPs" action can
     * confirm before deleting. Only the OTP category is eligible: a message
     * that merely contains an OTP code but was categorized elsewhere is not
     * counted.
     */
    suspend fun countOtpOlderThan(cutoffMs: Long): Int

    /**
     * Deletes messages categorized [Category.OTP] older than [cutoffMs]
     * through the same batched path as [deleteMessages] (chunked single
     * transaction + system-provider sync).
     *
     * @return the number of messages deleted.
     */
    suspend fun deleteOtpOlderThan(cutoffMs: Long): Int

    suspend fun setReadForMessages(
        ids: List<Long>,
        read: Boolean,
    )

    suspend fun setReadForThreads(
        threadIds: List<Long>,
        read: Boolean,
    )

    /**
     * Conversations under the [category] pill (null = whole inbox) that
     * would be affected by [markCategoryRead]: the pill's listing, narrowed
     * to those with an unread message.
     */
    suspend fun unreadConversationCount(category: Category?): Int

    /**
     * Marks every unread message of every conversation listed under the
     * [category] pill (null = whole inbox) as read. Selection and the Room
     * update share one transaction; the phone's SMS store (only the messages
     * that were unread) and the notifications follow AFTER the commit.
     * Archived and binned messages are left as they are.
     *
     * @return the number of conversations marked.
     */
    suspend fun markCategoryRead(category: Category?): Int

    suspend fun archiveThreads(
        threadIds: List<Long>,
        archived: Boolean = true,
    )

    suspend fun unreadCountInThreads(threadIds: List<Long>): Int

    suspend fun archive(
        messageId: Long,
        archived: Boolean = true,
    )

    /**
     * Ingests an incoming SMS: runs the categorizer and parsers, persists the
     * message plus any derived account / transaction / reminder rows, and
     * returns the enriched entity.
     */
    suspend fun insertIncoming(
        sender: String,
        body: String,
        timestampMs: Long,
        /**
         * The system-provider row id (`content://sms/<id>`) the default-app
         * write produced, when known. Linking it lets delete commits remove
         * the provider row too, instead of silently no-oping.
         */
        systemSmsId: Long? = null,
    ): MessageEntity

    /**
     * Outcome of [ingestIncoming]: the stored entity plus whether the row
     * already existed (a concurrent catch-up import won the `systemSmsId`
     * race). Exactly one of the two paths may notify; [duplicate] is the
     * receiver's cue that the import path owns this message's notification.
     */
    data class IncomingIngest(
        val entity: MessageEntity,
        val duplicate: Boolean,
    )

    /**
     * Like [insertIncoming], but reports whether the message row already
     * existed under the same `systemSmsId` (inserted first by a racing
     * catch-up import). Implementations that cannot race default to
     * `duplicate = false`.
     */
    suspend fun ingestIncoming(
        sender: String,
        body: String,
        timestampMs: Long,
        systemSmsId: Long? = null,
        /**
         * The sender's network (SMSC) timestamp from the PDU, when the
         * network reported one - stored as [MessageEntity.dateSent] beside
         * the received [timestampMs]. Null = unknown; never invented.
         */
        dateSentMs: Long? = null,
        /**
         * The provider's `thread_id` for the row the default-app write
         * produced - the platform's own conversation identity, THE primary
         * thread anchor (see [app.jubudu.data.repository.ThreadIdentity]).
         * Null when the provider write failed or the id could not be read
         * back; the sender key then decides the thread.
         */
        providerThreadId: Long? = null,
    ): IncomingIngest = IncomingIngest(insertIncoming(sender, body, timestampMs, systemSmsId), duplicate = false)

    // region MMS

    /**
     * Stores the pending row for a just-announced MMS (m-notification-ind):
     * an empty-bodied message in [app.jubudu.data.db.MmsStatus.PENDING]
     * that the conversation renders as "downloading" until
     * [completeMmsDownload] or [markMmsFailed] resolves it.
     */
    suspend fun insertMmsNotification(
        sender: String,
        timestampMs: Long,
        transactionId: String,
        contentLocation: String,
        subscriptionId: Int? = null,
    ): MessageEntity = insertIncoming(sender, "", timestampMs)

    /**
     * Finalizes a downloaded MMS: the text part becomes the body (run
     * through the normal categorization/extraction pipeline), attachment
     * metadata rows are written, the row is re-attributed to [sender] when
     * the notification lacked one, and group recipients are recorded on the
     * row. Returns the updated entity for notification routing, or null
     * when the row no longer exists.
     */
    suspend fun completeMmsDownload(
        messageId: Long,
        sender: String?,
        body: String,
        recipients: List<String>,
        attachments: List<MmsAttachmentDraft>,
    ): MessageEntity? = null

    /** Marks a pending MMS row [app.jubudu.data.db.MmsStatus.FAILED] (retry exhausted). */
    suspend fun markMmsFailed(messageId: Long) {}

    /**
     * Stores one MMS read out of the system MMS provider by the history
     * import (issues #94, #112), already DOWNLOADED - its content came from
     * the provider, so there is nothing to fetch.
     *
     * [address] is the other party and names the thread: the sender of a
     * received row, the recipient of a sent one. [isOutgoing] is true for a
     * row from the provider's SENT box; it is stored as the user's own
     * message at [app.jubudu.data.db.DeliveryStatus.SENT] - another app
     * sent it and no delivery report exists, so DELIVERED is never claimed.
     *
     * Idempotent: [systemMmsId] is unique, so re-importing a page can never
     * duplicate a message. Returns the stored row, or null when the id was
     * already present (nothing written) - which also tells the caller not
     * to write attachment files for it.
     */
    suspend fun insertImportedMms(
        systemMmsId: Long,
        address: String,
        isOutgoing: Boolean,
        body: String,
        timestampMs: Long,
        dateSentMs: Long?,
        isRead: Boolean,
        providerThreadId: Long?,
        subscriptionId: Int?,
        recipients: List<String>,
        attachments: List<MmsAttachmentDraft>,
        dateKnown: Boolean = true,
    ): MessageEntity? = null

    /**
     * Flips a FAILED MMS row back to PENDING for a user-initiated retry;
     * returns the row (carrying its stored content location) or null when
     * it is gone or has no location to retry.
     */
    suspend fun markMmsPendingForRetry(messageId: Long): MessageEntity? = null

    // endregion

    /**
     * Re-runs categorization and extraction over every stored message in
     * paged batches (one transaction per page, so cancellation between pages
     * leaves the database consistent).
     *
     * @param checkpoints where to record progress after each committed page
     *   and where to resume from: a stored checkpoint makes the run continue
     *   after the last committed page instead of starting over (see
     *   [RecategorizeCheckpointStore]). Null = no checkpointing, always a
     *   full pass from the first row.
     * @param onProgress called after each committed page with
     *   (processed, total); also called once up front with (processed so
     *   far, total) - (0, total) for a run from the first row.
     * @return the number of messages re-categorized, including the pages a
     *   resumed run did not have to repeat.
     */
    suspend fun recategorizeAll(
        checkpoints: RecategorizeCheckpointStore? = null,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): Int

    /**
     * Re-sorts only the messages whose sender contains [senderCore], returning
     * how many were processed.
     *
     * This is what makes a rule added from a message take effect at once: a
     * sender-bound rule can only affect that sender's messages, so re-sorting
     * the whole inbox for it would be minutes of work for a handful of rows.
     * Rules NOT bound to a sender still need the full re-sort - the caller is
     * expected to tell the user so rather than silently doing nothing.
     */
    suspend fun recategorizeSenderCore(senderCore: String): Int

    /**
     * Sets or clears the user's own category choice on [messageIds] in pages (the
     * only writer of `userCategory`).
     *
     * - [Category.SPAM]: stored as a final override; the row is spam whatever the rules say,
     *   with no sub-category, no extracted code and no finance rows.
     * - any other category: "never spam" marker, see [markNotSpam].
     * - `null`: clears the choice and re-classifies those rows.
     *
     * The classifier still runs, so `matchedRuleId` keeps recording what the rules would do.
     */
    suspend fun setVerdict(
        messageIds: List<Long>,
        category: Category?,
        /** Marking time to keep (a settings restore passes the original); null = now. */
        markedAt: Long? = null,
    )

    /**
     * "Not spam" = never spam: each row is classified normally on every sort but with spam rules,
     * spam directory entries and the scam stage ignored, so later rules still move it between
     * the non-spam categories. `userCategory` stores the non-spam category chosen now (a marker).
     */
    suspend fun markNotSpam(messageIds: List<Long>)

    /**
     * The current choice (category, marking time) of each received, live message among [messageIds]
     * (a null category = no choice). Sent and deleted messages are left out. Feeds the undo of a
     * manual choice and the count shown after it.
     */
    suspend fun verdictChoices(messageIds: List<Long>): Map<Long, Pair<Category?, Long?>> = emptyMap()

    /** Puts back choices read by [verdictChoices] (the undo of a manual choice). */
    suspend fun restoreVerdicts(previous: Map<Long, Pair<Category?, Long?>>) {
        previous.entries
            .groupBy({ it.value }, { it.key })
            .forEach { (choice, ids) -> setVerdict(ids, choice.first, choice.second) }
    }

    /** Every stored manual choice, keyed (sender key, timestamp, body hash) for the settings backup. */
    suspend fun verdictRecords(): List<app.jubudu.data.backup.VerdictRecord>

    /** Re-attaches backed-up choices to the messages they identify (through [setVerdict]); returns how many matched. */
    suspend fun attachVerdicts(records: List<app.jubudu.data.backup.VerdictRecord>): Int

    /** Live message ids of the given conversations (what a conversation-level verdict applies to). */
    suspend fun messageIdsInThreads(threadIds: List<Long>): List<Long>

    /** Messages with a manual choice, classified against the CURRENT rules, updated live. */
    fun observeVerdictInventory(): Flow<app.jubudu.domain.rules.VerdictInventory>

    /**
     * Updates the derived per-row `isBlockedSender` cache for [sender]'s
     * existing rows. NOT the blocking authority - that is the settings
     * blocklist set, written via [app.jubudu.data.repository.SenderBlocker]
     * (which calls this to keep the cache honest).
     */
    suspend fun setBlocked(
        sender: String,
        blocked: Boolean,
    )

    /**
     * Moves [sender]'s live thread messages to the recycle bin (or deletes
     * them outright when the bin is off) - the "blocking hides the existing
     * conversation" effect. Provider copies are removed like a committed
     * delete. No-op when the sender has no thread.
     */
    suspend fun binThreadForSender(sender: String) {}

    /** Distinct senders flagged blocked at the row level (legacy reconcile input). */
    suspend fun legacyBlockedSenderFlags(): List<String> = emptyList()

    /** The switches of the conversation with [sender] (F24); [ConversationSettings.NONE] when none is set. */
    fun observeConversationSettings(sender: String): Flow<ConversationSettings> = kotlinx.coroutines.flow.flowOf(ConversationSettings.NONE)

    /**
     * Stores the switches of the conversation with [sender] and re-sorts that conversation only (spec 5.2). "I use this company"
     * also becomes relationship evidence for the sender and its brand. Returns how many messages were re-decided.
     */
    suspend fun setConversationSettings(
        sender: String,
        settings: ConversationSettings,
    ): Int = 0
}
