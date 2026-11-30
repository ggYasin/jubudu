package app.jubudu.mms

import android.content.Context
import app.jubudu.data.db.MmsStatus
import app.jubudu.data.repository.MessageRepository
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.diagnostics.DiagField.Companion.id
import app.jubudu.diagnostics.DiagField.Companion.mime
import app.jubudu.notification.IncomingMessageRouter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The incoming-MMS pipeline behind the two receivers:
 *
 * 1. [onNotification] - a WAP push (`m-notification-ind`) arrives: parse
 *    it, store the PENDING row, start the carrier download.
 * 2. [onDownloadResult] - the platform reports the download outcome:
 *    parse the staged `m-retrieve-conf`, store attachments and the text
 *    body, and notify through the SAME router SMS uses; or retry once,
 *    then leave a visible FAILED row the user can tap to retry.
 *
 * Everything here is defensive: junk PDUs are dropped (notification) or
 * marked failed (retrieve) - never thrown.
 */
@Singleton
class MmsInbound
    @Inject
    constructor(
        private val messageRepository: MessageRepository,
        private val downloader: MmsDownloader,
        private val attachmentStore: AttachmentStore,
        private val incomingMessageRouter: IncomingMessageRouter,
    ) {
        /**
         * Handles an `m-notification-ind` push that arrived on
         * [subscriptionId] (null = unknown / single SIM; the retrieve then
         * rides the system default). @return the stored pending row's id, or
         * null when the PDU did not parse (dropped).
         */
        suspend fun onNotification(
            pdu: ByteArray,
            timestampMs: Long = System.currentTimeMillis(),
            subscriptionId: Int? = null,
        ): Long? {
            val notification = MmsNotificationParser.parse(pdu, nowMs = timestampMs) ?: return null
            // The notification names the sender (or defers it with the
            // insert-address token) and says how big the content is; the
            // size is what a "download keeps failing" report needs.
            Diag.i(
                TAG,
                "mms notification parsed",
                flag("senderKnown", !notification.sender.isNullOrEmpty()),
                count("declaredBytes", notification.messageSizeBytes ?: -1L),
                flag("sim", subscriptionId != null),
            )
            val entity =
                messageRepository.insertMmsNotification(
                    // The insert-address token leaves the sender to the
                    // retrieve-conf; an empty sender is re-attributed there.
                    sender = notification.sender.orEmpty(),
                    timestampMs = timestampMs,
                    transactionId = notification.transactionId,
                    contentLocation = notification.contentLocation,
                    subscriptionId = subscriptionId,
                )
            // The retrieve rides the SIM the notification arrived on (issue
            // #135: the download once used the default manager while the
            // send path chose its SIM - the same drift as the grant bug).
            // A replayed push whose row is already past PENDING needs no second download.
            if (entity.mmsStatus == MmsStatus.PENDING) {
                downloader.download(entity.id, notification.contentLocation, attempt = 0, subscriptionId = subscriptionId)
            }
            return entity.id
        }

        /** A3: re-ingests the raw pushes that were spooled but never stored (the process died or the insert failed). */
        suspend fun retryPending(context: Context) {
            for (item in PendingPushStore.pending(context)) {
                try {
                    onNotification(item.pdu, timestampMs = item.timestampMs, subscriptionId = item.subscriptionId)
                    item.file.delete()
                } catch (e: Exception) {
                    Diag.w(TAG, "spooled mms notification retry failed", e)
                }
            }
        }

        /**
         * Handles the platform's download result for [messageId];
         * [subscriptionId] is the SIM that attempt rode, and the one retry
         * rides it again.
         */
        suspend fun onDownloadResult(
            messageId: Long,
            succeeded: Boolean,
            attempt: Int,
            subscriptionId: Int? = null,
            contentLocation: suspend () -> String?,
        ) {
            if (succeeded) {
                complete(messageId)
                return
            }
            val location = contentLocation()
            val retrying = attempt < MAX_ATTEMPTS - 1 && location != null
            Diag.w(
                TAG,
                "mms download attempt failed",
                null,
                id("message", messageId),
                count("attempt", attempt),
                flag("locationKnown", location != null),
                flag("retrying", retrying),
            )
            if (retrying) {
                // One transient-failure retry, then give up visibly.
                downloader.download(messageId, location!!, attempt = attempt + 1, subscriptionId = subscriptionId)
            } else {
                messageRepository.markMmsFailed(messageId)
            }
        }

        /** User tapped a FAILED row: flip it back to PENDING and re-download. */
        suspend fun retry(messageId: Long) {
            val row = messageRepository.markMmsPendingForRetry(messageId)
            if (row == null) {
                Diag.w(TAG, "mms retry for missing message", null, id("message", messageId))
                return
            }
            val location = row.mmsContentLocation
            if (location == null) {
                // Without the content location there is nothing to fetch:
                // the row stays PENDING forever - a user-visible dead end.
                Diag.w(TAG, "mms retry without content location", null, id("message", messageId))
                return
            }
            // A retry burns the single automatic retry too: attempt starts
            // at the last slot so the next failure goes straight to FAILED.
            // The row remembers the SIM the notification arrived on.
            downloader.download(messageId, location, attempt = MAX_ATTEMPTS - 1, subscriptionId = row.subscriptionId)
        }

        private suspend fun complete(messageId: Long) {
            val staged = attachmentStore.stagingFile(messageId)
            val parsed =
                try {
                    staged.takeIf { it.exists() }?.readBytes()?.let(MmsRetrieveConfParser::parse)
                } catch (e: Exception) {
                    Diag.e(TAG, "staged mms pdu unreadable", e, id("message", messageId), count("stagedBytes", staged.length()))
                    null
                }
            if (parsed == null) {
                // "Downloaded" but unreadable is a failure the user can
                // retry. A zero-length staging file means the platform
                // reported success without writing anything.
                Diag.w(
                    TAG,
                    "mms retrieve-conf unusable",
                    null,
                    id("message", messageId),
                    flag("stagedFileExists", staged.exists()),
                    count("stagedBytes", staged.length()),
                )
                staged.delete()
                messageRepository.markMmsFailed(messageId)
                return
            }
            parsed.attachments.forEachIndexed { index, part ->
                Diag.d(
                    TAG,
                    "mms attachment received",
                    id("message", messageId),
                    count("index", index),
                    mime(part.mimeType),
                    count("bytes", part.data.size),
                )
            }
            // How many parties the message was addressed to (group MMS is
            // attributed to its sender today) - a count, never the parties.
            val groupSize = parsed.recipients.size
            Diag.i(
                TAG,
                "mms retrieve-conf parsed",
                id("message", messageId),
                count("attachments", parsed.attachments.size),
                count("attachmentBytes", parsed.attachments.sumOf { it.data.size.toLong() }),
                flag("senderKnown", !parsed.sender.isNullOrEmpty()),
                count("groupSize", groupSize),
            )
            val drafts = attachmentStore.write(messageId, parsed.attachments)
            val entity =
                messageRepository.completeMmsDownload(
                    messageId = messageId,
                    sender = parsed.sender,
                    body = parsed.text,
                    recipients = parsed.recipients,
                    attachments = drafts,
                )
            staged.delete()
            // An MMS notifies exactly like an SMS: same router, same gates
            // (blocked senders silent, categories decide the channel).
            if (entity != null) incomingMessageRouter.route(entity)
        }

        companion object {
            private const val TAG = "MmsInbound"

            /** Total download attempts: the initial one plus one retry. */
            const val MAX_ATTEMPTS = 2
        }
    }
