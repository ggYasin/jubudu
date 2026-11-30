package app.jubudu.work

import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.db.searchBodyFor
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.repository.ThreadIdentity
import app.jubudu.di.IoDispatcher
import app.jubudu.domain.model.Category
import app.jubudu.mms.SendFailureReason
import app.jubudu.sms.AccentFold
import app.jubudu.sms.PendingSend
import app.jubudu.sms.SmsSender
import app.jubudu.ui.common.UiPrefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Message scheduling: a scheduled message is a normal outgoing Room row at
 * [DeliveryStatus.SCHEDULED] with a `scheduledAt` fire time - visible
 * in-thread as a "scheduled" bubble, durable across restarts, and NOT yet
 * written to the system SMS provider (nothing was sent; other SMS apps must
 * not see a phantom sent message).
 *
 * Firing goes through [SmsSender.sendScheduled]: provider row, SENDING, the
 * SIM chosen at scheduling time, multipart, the normal report lifecycle -
 * a failed eventual send lands in the existing FAILED + retry flow.
 * Alarms do not survive reboots or clock changes; [rearmAll] re-registers
 * every pending schedule and fires overdue ones immediately.
 */
@Singleton
class MessageScheduler
    @Inject
    constructor(
        private val messageDao: MessageDao,
        private val smsSender: SmsSender,
        private val alarms: ScheduledSendAlarms,
        private val uiPrefs: UiPrefs,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        /**
         * Persists [body] as a scheduled message to [destination] and arms
         * its alarm. [delayedSend] marks it as an F20 delayed send (the
         * pending bar), not a message planned for a time. The row's timestamp mirrors [scheduledAtMs] so the
         * bubble sits at its future position in the thread.
         *
         * @return the Room row id of the scheduled message.
         */
        suspend fun schedule(
            destination: String,
            body: String,
            subscriptionId: Int?,
            scheduledAtMs: Long,
            delayedSend: Boolean = false,
        ): Long =
            withContext(ioDispatcher) {
                // Same opt-in auto accent-fold as SmsSender.send, applied at
                // scheduling time because the persisted body IS what
                // sendScheduled later dispatches - the scheduled bubble must
                // show exactly what will go on the wire.
                val sendBody = if (uiPrefs.stripAccents.first()) AccentFold.foldIfItSaves(body) else body
                val normalized = SenderNormalizer.normalize(destination)
                // No provider row exists until dispatch (SmsSender then
                // records the provider thread on this row).
                val threadId = ThreadIdentity.resolve(messageDao, destination, normalized, providerThreadId = null)
                val messageId =
                    messageDao.insert(
                        MessageEntity(
                            threadId = threadId,
                            sender = destination,
                            normalizedSender = normalized,
                            body = sendBody,
                            searchBody = searchBodyFor(sendBody),
                            timestamp = scheduledAtMs,
                            isRead = true,
                            category = Category.PERSONAL,
                            isOutgoing = true,
                            deliveryStatus = DeliveryStatus.SCHEDULED,
                            subscriptionId = subscriptionId,
                            scheduledAt = scheduledAtMs,
                            // F20: a delayed send is marked when it is created,
                            // atomically with the insert; the claim at send
                            // time clears it. Nothing else decides "pending".
                            matchedRuleId = if (delayedSend) PendingSend.MARKER else null,
                        ),
                    )
                alarms.arm(messageId, scheduledAtMs)
                messageId
            }

        /**
         * Moves a pending schedule to [scheduledAtMs] and re-arms its alarm.
         * The user chose this time, so the row becomes a plain scheduled
         * message even when it began as a delayed send (the pending bubble's
         * "Edit time"): it must not keep the delayed-send marker, whose
         * 2-minute grace and longest-delay re-timing would otherwise fail or
         * move it at the next app start.
         */
        suspend fun reschedule(
            messageId: Long,
            scheduledAtMs: Long,
        ) {
            withContext(ioDispatcher) {
                if (messageDao.markUserScheduled(messageId, scheduledAtMs) > 0) {
                    alarms.arm(messageId, scheduledAtMs)
                }
            }
        }

        /**
         * Cancels a pending schedule: alarm cleared, row deleted outright -
         * nothing was ever sent, so there is no history worth a recycle-bin
         * trip (matching the user's mental model of "cancel").
         *
         * The delete is [MessageDao.deleteIfScheduled] - a compare-and-set
         * on SCHEDULED, NOT a read-then-delete: a cancel racing the alarm's
         * fire must have exactly one winner. If the fire's
         * `markDispatchedFromSchedule` claims first, this delete matches
         * nothing and the sent row (now SENDING) is left alone; if this
         * delete wins, the fire's claim matches nothing and it rolls back
         * its provider row without touching the radio.
         */
        suspend fun cancel(messageId: Long) {
            withContext(ioDispatcher) {
                alarms.cancel(messageId)
                messageDao.deleteIfScheduled(messageId)
            }
        }

        /**
         * Cancels a DELAYED send (GitHub #40) - same exactly-once contest
         * as [cancel], but the caller needs the message body back so it can
         * be restored into the composer for editing.
         *
         * @return the persisted body when THIS cancel won (the message will
         *   never be sent), or null when it lost - the row is gone or the
         *   fire already claimed it, so the message is (being) sent and
         *   restoring its text would duplicate it. The body is read before
         *   the compare-and-set delete, which is safe because a message
         *   body is immutable once persisted.
         */
        suspend fun cancelDelayed(messageId: Long): String? =
            withContext(ioDispatcher) {
                alarms.cancel(messageId)
                val body =
                    messageDao
                        .getById(messageId)
                        ?.takeIf { it.deliveryStatus == DeliveryStatus.SCHEDULED }
                        ?.body ?: return@withContext null
                if (messageDao.deleteIfScheduled(messageId) > 0) body else null
            }

        /** One lock per conversation: sends of one thread go to the radio one at a time, in order. */
        private val conversationLocks = ConcurrentHashMap<String, Mutex>()

        /**
         * Sends [messageId] through the exactly-once claim. For a delayed send,
         * every EARLIER pending send of the same conversation goes out first
         * (in fire-time order), under a per-conversation lock, so the queue
         * order holds even when two alarms fire together or "Send now" is
         * tapped on a later message.
         */
        private suspend fun sendInOrder(messageId: Long) {
            val row = messageDao.getById(messageId) ?: return
            val lock = conversationLocks.getOrPut(row.normalizedSender) { Mutex() }
            lock.withLock {
                if (PendingSend.isPending(row)) {
                    val order = compareBy<MessageEntity>({ it.scheduledAt ?: Long.MAX_VALUE }, { it.id })
                    messageDao
                        .scheduledMessages()
                        .filter { PendingSend.isPending(it) && it.normalizedSender == row.normalizedSender && order.compare(it, row) < 0 }
                        .sortedWith(order)
                        .forEach { earlier ->
                            alarms.cancel(earlier.id)
                            smsSender.sendScheduled(earlier.id)
                        }
                }
                smsSender.sendScheduled(messageId)
            }
        }

        /** Fires a pending schedule right now (the bubble's "Send now"). */
        suspend fun sendNow(messageId: Long) {
            withContext(ioDispatcher) {
                alarms.cancel(messageId)
                sendInOrder(messageId)
            }
        }

        /** Alarm target: dispatches the message when its time arrives. */
        suspend fun fire(messageId: Long) {
            withContext(ioDispatcher) {
                sendInOrder(messageId)
            }
        }

        /**
         * Re-registers every pending schedule (after boot, a time-set or a
         * timezone change, and at every app start). A PLANNED schedule whose
         * moment passed while the device was off fires immediately; future
         * ones get fresh alarms. A user-scheduled (not delayed) send at most [SCHEDULED_GRACE_MS] late is sent; later it becomes
         * FAILED ("phone was off at the scheduled time") with Retry and a notification (A7).
         *
         * A DELAYED send (marked, see [PendingSend]) is only a few seconds of
         * undo window, so it must never go out hours late:
         * - overdue by at most [PendingSend.GRACE_MS]: sent now;
         * - overdue by more: flipped to FAILED with
         *   [SendFailureReason.APP_STOPPED] (the text stays, Retry works) and
         *   returned so the caller can notify;
         * - further away than the longest delay: it is a user-scheduled message
         *   wrongly carrying the marker; the marker is cleared and it keeps its time.
         *
         * @return the delayed sends that were too late and are now FAILED.
         */
        suspend fun rearmAll(nowMs: Long = System.currentTimeMillis()): List<MessageEntity> =
            withContext(ioDispatcher) {
                val tooLate = mutableListOf<MessageEntity>()
                for (message in messageDao.scheduledMessages()) {
                    val at = message.scheduledAt ?: continue
                    // A delayed send is never further away than the longest delay: a marked row
                    // beyond it is a user-scheduled message that carries the marker by mistake
                    // (this bug's stuck rows). Clear it so it is armed for ITS time, not re-timed.
                    if (PendingSend.isPending(message) && at - nowMs > PendingSend.MAX_DELAY_MS) {
                        messageDao.markUserScheduled(message.id, at)
                    }
                    val delayed = PendingSend.isPending(messageDao.getById(message.id) ?: message)
                    when {
                        // A7: a user-scheduled send more than an hour late is not sent behind the user's back.
                        (delayed && at <= nowMs - PendingSend.GRACE_MS) || (!delayed && at <= nowMs - SCHEDULED_GRACE_MS) -> {
                            if (messageDao.markFailedFromSchedule(message.id, SendFailureReason.APP_STOPPED.name) > 0) {
                                alarms.cancel(message.id)
                                tooLate += message
                            }
                        }

                        at <= nowMs -> {
                            sendInOrder(message.id)
                        }

                        else -> {
                            alarms.arm(message.id, at)
                        }
                    }
                }
                tooLate
            }

        /** Whether the next schedule will fire exactly (drives the picker hint). */
        fun exactAlarmsAllowed(): Boolean = alarms.exactAlarmsAllowed()

        private companion object {
            /** A user-scheduled send later than this after its time is not sent (A7). */
            const val SCHEDULED_GRACE_MS = 60 * 60 * 1000L
        }
    }
