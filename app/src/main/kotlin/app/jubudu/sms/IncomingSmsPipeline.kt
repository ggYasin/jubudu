package app.jubudu.sms

import android.content.Context
import android.net.Uri
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.repository.MessageRepository
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.diagnostics.DiagField.Companion.id
import app.jubudu.diagnostics.DiagField.Companion.label
import app.jubudu.diagnostics.DiagField.Companion.sender
import app.jubudu.notification.IncomingMessageRouter
import app.jubudu.receiver.SmsReceiver.Part
import app.jubudu.work.ReminderAlarmScheduler
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What one incoming SMS goes through once its PDUs are decoded and merged:
 * provider write, thread lookup, ingest (classification), SIM stamp,
 * reminders, notification. Moved unchanged out of `SmsReceiver` so the
 * receiver and the debug-only inject entry share ONE path.
 *
 * SAFETY ORDER: the provider write is the first thing [deliver] does (after
 * logging and parameter handling) - an incoming SMS must never be lost to a
 * failure in anything that follows. `IncomingSmsPipelineConventionTest` pins it.
 */
@Singleton
class IncomingSmsPipeline internal constructor(
    private val steps: Steps,
) {
    @Inject
    constructor(
        telephonyWriter: TelephonyWriter,
        messageRepository: MessageRepository,
        messageDao: MessageDao,
        reminderAlarmScheduler: ReminderAlarmScheduler,
        incomingMessageRouter: IncomingMessageRouter,
    ) : this(
        object : Steps {
            override fun writeInbox(
                sender: String,
                body: String,
                timestampMs: Long,
                sentAtMs: Long?,
            ): Uri? = telephonyWriter.writeInbox(sender, body, timestampMs, sentAtMs)

            override fun threadIdOf(uri: Uri): Long? = telephonyWriter.threadIdOf(uri)

            override suspend fun ingestIncoming(
                sender: String,
                body: String,
                timestampMs: Long,
                systemSmsId: Long?,
                sentAtMs: Long?,
                providerThreadId: Long?,
            ): MessageRepository.IncomingIngest =
                messageRepository.ingestIncoming(
                    sender,
                    body,
                    timestampMs,
                    systemSmsId,
                    dateSentMs = sentAtMs,
                    providerThreadId = providerThreadId,
                )

            override suspend fun setSubscriptionId(
                messageId: Long,
                subscriptionId: Int,
            ) = messageDao.setSubscriptionId(messageId, subscriptionId)

            override suspend fun scheduleReminders(messageId: Long) = reminderAlarmScheduler.scheduleForMessage(messageId)

            override suspend fun route(entity: MessageEntity) = incomingMessageRouter.route(entity)
        },
    )

    /**
     * The collaborators the pipeline calls, as one narrow seam so tests can
     * record the ORDER of calls with fakes (the real classes are final).
     */
    internal interface Steps {
        fun writeInbox(
            sender: String,
            body: String,
            timestampMs: Long,
            sentAtMs: Long?,
        ): Uri?

        fun threadIdOf(uri: Uri): Long?

        suspend fun ingestIncoming(
            sender: String,
            body: String,
            timestampMs: Long,
            systemSmsId: Long?,
            sentAtMs: Long?,
            providerThreadId: Long?,
        ): MessageRepository.IncomingIngest

        suspend fun setSubscriptionId(
            messageId: Long,
            subscriptionId: Int,
        )

        suspend fun scheduleReminders(messageId: Long)

        suspend fun route(entity: MessageEntity)
    }

    /**
     * @param writeProvider false skips the provider write and thread lookup
     *   (as if the app were not the default SMS app); everything else runs.
     * @param delivery / [receivedAtMs] only pair the log lines with the
     *   receiver's "deliver received" line; 0 = not from a broadcast.
     */
    suspend fun deliver(
        merged: Part,
        subscriptionId: Int?,
        writeProvider: Boolean = true,
        earlyUri: Uri? = null,
        delivery: Long = 0L,
        receivedAtMs: Long = System.currentTimeMillis(),
    ) {
        // Keep the provider row id: without it a later delete commit cannot
        // remove the provider copy, resurrecting the message in other apps.
        // A failed provider write (null) degrades to a Room-only row - the
        // message MUST stay visible in the app either way.
        val providerUri =
            if (earlyUri != null) earlyUri else if (writeProvider) steps.writeInbox(merged.sender, merged.body, merged.timestampMs, merged.sentAtMs) else null
        val systemSmsId = providerUri?.lastPathSegment?.toLongOrNull()
        // The platform's conversation id for the row - the primary thread
        // anchor (issue #42); null degrades to the sender key.
        val providerThreadId = providerUri?.let(steps::threadIdOf)
        val ingest =
            steps.ingestIncoming(
                merged.sender,
                merged.body,
                merged.timestampMs,
                systemSmsId,
                sentAtMs = merged.sentAtMs,
                providerThreadId = providerThreadId,
            )
        val entity = ingest.entity
        // Provenance for dual-SIM users: which SIM received the message.
        // Recorded post-ingest (the ingestion contract is subscription-
        // agnostic); a duplicate row keeps the import's NULL - harmless.
        if (subscriptionId != null && !ingest.duplicate) {
            steps.setSubscriptionId(entity.id, subscriptionId)
        }
        steps.scheduleReminders(entity.id)
        // The delivery number pairs this line with its "deliver received";
        // elapsedMs is how long the platform's broadcast window was used.
        Diag.i(
            TAG,
            "ingested",
            sender(merged.sender),
            count("delivery", delivery),
            count("elapsedMs", System.currentTimeMillis() - receivedAtMs),
            id("message", entity.id),
            id("thread", entity.threadId),
            label("category", entity.category),
            label("sub", entity.subCategory),
            flag("providerRow", systemSmsId != null),
            flag("providerThread", providerThreadId != null),
            flag("duplicate", ingest.duplicate),
            flag("sim", subscriptionId != null),
        )
        // Duplicate = a concurrent catch-up import committed this provider
        // row first. The import sees the row as post-watermark (it just
        // arrived) and notifies it; notifying here too would double-post.
        if (ingest.duplicate) return
        steps.route(entity)
    }

    companion object {
        private const val TAG = "SmsReceiver"

        /**
         * A2: the phone-store write with NO dependency on the Hilt graph or the rule pack (only a [Context]), called by the
         * receiver before anything else is built. Returns the row uri, or null (not the default app, or the write failed).
         */
        fun writeInboxEarly(
            context: Context,
            merged: Part,
            subscriptionId: Int?,
        ): Uri? =
            try {
                TelephonyWriter(context.applicationContext)
                    .writeInbox(merged.sender, merged.body, merged.timestampMs, merged.sentAtMs, subscriptionId)
            } catch (e: Exception) {
                Diag.e(TAG, "early provider write failed", e)
                null
            }

    }
}
