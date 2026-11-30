package app.jubudu.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.db.searchBodyFor
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.repository.ThreadIdentity
import app.jubudu.di.IoDispatcher
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.diagnostics.DiagField.Companion.id
import app.jubudu.domain.iranrules.IranRelationshipIndex
import app.jubudu.domain.model.Category
import app.jubudu.mms.SendFailureReason
import app.jubudu.receiver.SmsSentReceiver
import app.jubudu.ui.common.UiPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends SMS messages via [SmsManager] and persists the outgoing message to
 * both the local Room database and the system SMS provider.
 *
 * The Room row is written with `isOutgoing = true` and
 * [DeliveryStatus.SENDING], plus the provider row's id as `systemSmsId`, so
 * [SmsSentReceiver] can record the radio's sent / delivery reports against
 * it - status survives restarts instead of living in screen state. Delivery
 * report requests are gated on the user's delivery-reports setting.
 *
 * Long bodies are divided into parts and sent as one multipart message; every
 * part carries its own sent / delivery report [PendingIntent] (tagged with the
 * part index) so [SmsSentReceiver] can aggregate worst-part status: any part
 * failing fails the message, and DELIVERED requires a delivery report for all
 * parts.
 */
@Singleton
class SmsSender
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val messageDao: MessageDao,
        private val telephonyWriter: TelephonyWriter,
        private val uiPrefs: UiPrefs,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val smsGateway: SmsGateway,
    ) {
        /**
         * Sends [body] to [destination] and records the message locally.
         *
         * @param subscriptionId the SIM to send with; null uses the system
         *   default [SmsManager] (single-SIM devices, or no choice made).
         * @return the Room row id of the persisted outgoing message. A
         *   dispatch failure after persistence marks the row FAILED and
         *   still returns the id (the bubble shows the failure).
         */
        suspend fun send(
            destination: String,
            body: String,
            subscriptionId: Int? = null,
        ): Long =
            withContext(ioDispatcher) {
                // Auto strip accents (opt-in, GitHub #17): fold accented
                // letters to their GSM-7 twins ONLY when that reduces the
                // billable segment count. Applied BEFORE persisting so the
                // bubble shows exactly what was sent - Pulse SMS strips
                // after display, which hides the rewrite from the user;
                // Jubudu keeps display == wire. resend/sendScheduled
                // reuse the stored (already folded) body.
                val sendBody = if (uiPrefs.stripAccents.first()) AccentFold.foldIfItSaves(body) else body
                val timestamp = System.currentTimeMillis()
                val providerUri = telephonyWriter.writeSent(destination, sendBody, timestamp)
                val systemSmsId = providerUri?.lastPathSegment?.toLongOrNull()
                val providerThreadId = providerUri?.let(telephonyWriter::threadIdOf)
                val messageId = persistToRoom(destination, sendBody, timestamp, systemSmsId, subscriptionId, providerThreadId)
                dispatch(messageId, destination, sendBody, providerUri?.toString(), subscriptionId)
                messageId
            }

        /**
         * Re-dispatches a previously failed outgoing message on the SAME Room
         * row: the bubble keeps its place (original timestamp) and flips back
         * to Sending. The message's own provider row is turned back into a
         * normal sent row (a fresh one is written only when it is gone);
         * nothing is ever deleted from the phone's SMS store. The row's
         * recorded SIM is reused, so a retry never silently switches SIMs.
         */
        suspend fun resend(messageId: Long) {
            withContext(ioDispatcher) {
                val message = messageDao.getById(messageId) ?: return@withContext
                if (!message.isOutgoing) return@withContext
                // Reuse the message's own provider row (turn it from FAILED
                // back into a normal sent row) instead of deleting it and
                // inserting a second one: the delete guard keeps the phone's
                // SMS store free of deletes, and a second row would show the
                // text twice in other SMS apps. Only when the row is gone
                // (never written, removed elsewhere) is a fresh one written.
                val providerUri =
                    message.systemSmsId?.let { telephonyWriter.markSent(it, message.sender, message.body, message.timestamp) }
                        ?: telephonyWriter.writeSent(message.sender, message.body, message.timestamp)
                val newSystemId = providerUri?.lastPathSegment?.toLongOrNull()
                newSystemId?.let { messageDao.releaseSystemSmsIdClaim(it, messageId) }
                messageDao.resetForResend(messageId, newSystemId)
                dispatch(messageId, message.sender, message.body, providerUri?.toString(), message.subscriptionId)
            }
        }

        /**
         * Dispatches a [DeliveryStatus.SCHEDULED] message through the normal
         * send path when its time arrives: fresh provider sent row, status
         * SENDING stamped with the actual send time, then the radio - with
         * the SIM recorded at scheduling time and the usual per-part report
         * intents (failures land in the existing FAILED + retry flow).
         *
         * @return true when THIS call dispatched; false when the row is gone
         *   or no longer scheduled (cancelled, or a duplicate alarm lost the
         *   compare-and-set claim - its provider row is rolled back).
         */
        suspend fun sendScheduled(messageId: Long): Boolean =
            withContext(ioDispatcher) {
                val message = messageDao.getById(messageId) ?: return@withContext false
                if (!message.isOutgoing || message.deliveryStatus != DeliveryStatus.SCHEDULED) {
                    return@withContext false
                }
                val now = System.currentTimeMillis()
                // Claim FIRST, write the provider row only for the winner: a
                // losing duplicate alarm never writes anything, so nothing
                // has to be rolled back (and the phone's SMS store is never
                // deleted from).
                val claimed = messageDao.markDispatchedFromSchedule(messageId, now, null)
                if (claimed == 0) return@withContext false
                val providerUri = telephonyWriter.writeSent(message.sender, message.body, now)
                val newSystemId = providerUri?.lastPathSegment?.toLongOrNull()
                newSystemId?.let { messageDao.releaseSystemSmsIdClaim(it, messageId) }
                messageDao.setSystemSmsId(messageId, newSystemId)
                // The row was threaded by sender key when scheduled (no
                // provider row existed); record the platform's thread now so
                // later messages of this person can anchor to it.
                ThreadIdentity
                    .anchorFor(message.sender, providerUri?.let(telephonyWriter::threadIdOf))
                    ?.let { messageDao.setProviderThreadId(messageId, it) }
                dispatch(messageId, message.sender, message.body, providerUri?.toString(), message.subscriptionId)
                true
            }

        /**
         * Hands the message to the radio. A synchronous throw is recorded as
         * FAILED on the row and swallowed - the persisted status IS the
         * failure signal callers observe (via [MessageDao.observeDeliveryStatus]).
         */
        private suspend fun dispatch(
            messageId: Long,
            destination: String,
            body: String,
            providerUri: String?,
            subscriptionId: Int?,
        ) {
            try {
                val parts = smsGateway.divideMessage(subscriptionId, body)
                // Worst-part status aggregation needs the denominator on the
                // row before any report can arrive.
                messageDao.setPartCount(messageId, parts.size)
                val requestDeliveryReports = uiPrefs.deliveryReports.first()
                // Every part carries its own report intents (tagged with its
                // index) so the receiver can apply worst-part semantics: any
                // part's failure fails the message, and DELIVERED is only
                // recorded once every part has a delivery report. With the
                // delivery-reports setting off no delivery intent is attached
                // at all: the message then honestly caps at Sent.
                val sentIntents =
                    ArrayList<PendingIntent>(parts.size).apply {
                        repeat(parts.size) { index ->
                            add(partPendingIntent(SmsSentReceiver.ACTION_SMS_SENT, destination, providerUri, index, parts.size))
                        }
                    }
                val deliveredIntents =
                    ArrayList<PendingIntent?>(parts.size).apply {
                        repeat(parts.size) { index ->
                            add(
                                if (requestDeliveryReports) {
                                    partPendingIntent(
                                        SmsSentReceiver.ACTION_SMS_DELIVERED,
                                        destination,
                                        providerUri,
                                        index,
                                        parts.size,
                                    )
                                } else {
                                    null
                                },
                            )
                        }
                    }
                smsGateway.sendMultipartTextMessage(
                    subscriptionId,
                    destination,
                    parts,
                    sentIntents,
                    deliveredIntents,
                )
            } catch (e: Exception) {
                // The radio never took the message (no SmsManager, a
                // rejected destination, dividing failed): the "our side"
                // failure, recorded as such so the bubble can say so and
                // the report shows the exception class. Destination never.
                Diag.e(
                    TAG,
                    "sms handover failed",
                    e,
                    id("message", messageId),
                    flag("providerRow", providerUri != null),
                    flag(
                        "defaultSubscription",
                        subscriptionId == null,
                    ),
                )
                messageDao.markFailed(messageId, SendFailureReason.DISPATCH_FAILED.name)
            }
        }

        private suspend fun persistToRoom(
            destination: String,
            body: String,
            timestampMs: Long,
            systemSmsId: Long?,
            subscriptionId: Int?,
            providerThreadId: Long?,
        ): Long {
            val normalized = SenderNormalizer.normalize(destination)
            val threadId = ThreadIdentity.resolve(messageDao, destination, normalized, providerThreadId)
            // A reply to a sender is relationship evidence for that sender (spec 2.4); a bare opt-out reply is not.
            IranRelationshipIndex.shared.recordSent(normalized, body, timestampMs)
            // A stale claim on a reused provider id is released, never replaced away.
            systemSmsId?.let { messageDao.releaseSystemSmsIdClaim(it, 0L) }
            val entity =
                MessageEntity(
                    threadId = threadId,
                    sender = destination,
                    normalizedSender = normalized,
                    body = body,
                    searchBody = searchBodyFor(body),
                    timestamp = timestampMs,
                    isRead = true,
                    category = Category.PERSONAL,
                    systemSmsId = systemSmsId,
                    isOutgoing = true,
                    deliveryStatus = DeliveryStatus.SENDING,
                    subscriptionId = subscriptionId,
                    providerThreadId = ThreadIdentity.anchorFor(destination, providerThreadId),
                )
            val id = messageDao.insertIgnore(entity)
            // Only a lost race can still collide; keep the message without the claim then.
            return if (id > 0L) id else messageDao.insertIgnore(entity.copy(systemSmsId = null))
        }

        private fun partPendingIntent(
            action: String,
            destination: String,
            providerUri: String?,
            partIndex: Int,
            partCount: Int,
        ): PendingIntent {
            val intent =
                Intent(context, SmsSentReceiver::class.java)
                    .setAction(action)
                    .putExtra(SmsSentReceiver.EXTRA_DESTINATION, destination)
                    .putExtra(SmsSentReceiver.EXTRA_PROVIDER_URI, providerUri)
                    .putExtra(SmsSentReceiver.EXTRA_PART_INDEX, partIndex)
                    .putExtra(SmsSentReceiver.EXTRA_PART_COUNT, partCount)
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE.getAndIncrement(),
                intent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private companion object {
            const val TAG = "SmsSender"
            val REQUEST_CODE =
                java.util.concurrent.atomic
                    .AtomicInteger(1000)
        }
    }
