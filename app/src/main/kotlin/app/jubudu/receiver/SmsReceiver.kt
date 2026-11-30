package app.jubudu.receiver

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import app.jubudu.R
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.diagnostics.DiagField.Companion.sender
import app.jubudu.domain.model.sentTimestampOrNull
import app.jubudu.notification.Channels
import app.jubudu.notification.NotificationIds
import app.jubudu.sms.IncomingSmsPipeline
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Handles `SMS_DELIVER` - the broadcast the platform sends only to the
 * default SMS app for every incoming message.
 *
 * Multipart messages arrive as several PDUs in one intent; parts are merged
 * per sender before ingestion. Each merged message is written to the system
 * SMS provider, run through the categorization pipeline, and then routed to
 * the appropriate notification - all by [IncomingSmsPipeline].
 */
class SmsReceiver : BroadcastReceiver() {
    /**
     * Not an `@AndroidEntryPoint`: Hilt would build the whole graph BEFORE [onReceive] runs, and a failure there would lose the
     * message (the platform deletes the PDU after delivery). The phone-store write happens first, from a bare Context; the
     * pipeline is looked up afterwards.
     */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun pipeline(): IncomingSmsPipeline
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val receivedAtMs = System.currentTimeMillis()
        val subscriptionId = extractSubscriptionId { key, def -> intent.getIntExtra(key, def) }
        // FIRST, before any decoding or write: a report that shows this line
        // with no matching "ingested" for the same delivery number proves the
        // broadcast reached the app and the process did not live to store it
        // (killed, or the platform's broadcast window ran out). Without it a
        // message lost before the provider write leaves no trace at all.
        // Only the PDU count and the SIM presence travel - never a PDU.
        val delivery = DELIVERIES.incrementAndGet()
        Diag.i(
            TAG,
            "deliver received",
            count("delivery", delivery),
            count("pdus", pduCount(intent)),
            flag("sim", subscriptionId != null),
        )
        // Received time is stamped ONCE, here, for every part of this
        // broadcast: it is when this device got the message (provider DATE).
        val parts = extractParts(intent, receivedAtMs = receivedAtMs)
        if (parts.isEmpty()) return

        // A2: the phone-store write first, needing nothing but the Context (no Hilt graph, no rule pack).
        val merged = mergeParts(parts)
        val uris = merged.map { IncomingSmsPipeline.writeInboxEarly(context, it, subscriptionId) }
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val incomingSmsPipeline = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java).pipeline()
                processIsolating(
                    merged,
                    onError = { part, e ->
                        // Structured fields only: the sender passes through the
                        // logger's phone-number drop; the body never reaches it.
                        Diag.e(
                            TAG,
                            "incoming message failed",
                            e,
                            sender(part.sender),
                            count("delivery", delivery),
                            count("parts", parts.size),
                        )
                        postFallbackNotification(context, part)
                    },
                ) { part ->
                    incomingSmsPipeline.deliver(
                        part,
                        subscriptionId,
                        earlyUri = uris[merged.indexOfFirst { it === part }],
                        delivery = delivery,
                        receivedAtMs = receivedAtMs,
                    )
                }
            } catch (e: Exception) {
                // The pipeline could not even be built: the phone store already has the rows; at least show them.
                Diag.e(TAG, "pipeline unavailable", e, count("delivery", delivery))
                merged.forEach { postFallbackNotification(context, it) }
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * One decoded PDU (or one merged message).
     *
     * @property timestampMs when THIS device received the message - the
     *   row's `timestamp` / provider `DATE`, exactly the split AOSP uses.
     * @property sentAtMs the sender's network (SMSC) timestamp from the PDU
     *   - provider `DATE_SENT` - or null when the network reported none
     *   (a 0 in the PDU). Before GitHub #45 the SMSC time was stored AS the
     *   received time, which made "received" a lie for delayed deliveries
     *   and left the two instants indistinguishable.
     */
    data class Part(
        val sender: String,
        val body: String,
        val timestampMs: Long,
        val sentAtMs: Long? = null,
    )

    companion object {
        private const val TAG = "SmsReceiver"

        /** Plain notification (sender and body) when ingest failed, so an arrival is never silent. */
        private fun postFallbackNotification(
            context: Context,
            part: Part,
        ) {
            try {
                Channels.ensureCreated(context)
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                val notification =
                    NotificationCompat
                        .Builder(context, Channels.MESSAGES)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(part.sender)
                        .setContentText(part.body)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(part.body))
                        .setAutoCancel(true)
                        .build()
                manager.notify(NotificationIds.MESSAGE_THREAD_BASE + (part.timestampMs % 10_000).toInt(), notification)
            } catch (e: Exception) {
                Diag.e(TAG, "fallback notification failed", e)
            }
        }

        /**
         * Process-local sequence pairing a "deliver received" line with its
         * "ingested" / "incoming message failed" outcome. Resets with the
         * process; the timestamps disambiguate across restarts.
         */
        private val DELIVERIES = AtomicLong()

        /**
         * How many PDUs the `SMS_DELIVER` intent carries, read as a count
         * only - the bytes themselves are never touched here. -1 when the
         * extra is missing or not an array (a malformed broadcast, which
         * [extractParts] then reports and drops).
         */
        @Suppress("DEPRECATION")
        internal fun pduCount(intent: Intent): Int =
            try {
                (intent.getSerializableExtra("pdus") as? Array<*>)?.size ?: -1
            } catch (_: Exception) {
                -1
            }

        /**
         * The subscription (SIM) the platform stamped on the `SMS_DELIVER`
         * broadcast, or null when absent/invalid. Both the historical
         * `"subscription"` extra and the documented
         * `SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX` key are consulted -
         * OEM stacks differ in which one they populate. Abstracted over a
         * getter lambda so the precedence rules are testable without a
         * broadcast.
         */
        internal fun extractSubscriptionId(getIntExtra: (key: String, default: Int) -> Int): Int? =
            sequenceOf("subscription", "android.telephony.extra.SUBSCRIPTION_INDEX")
                .map { getIntExtra(it, -1) }
                .firstOrNull { it >= 0 }

        /**
         * Decodes the PDUs from an `SMS_DELIVER` intent. Malformed PDUs are a
         * documented source of runtime exceptions from
         * [Telephony.Sms.Intents.getMessagesFromIntent]; since this runs
         * directly in [onReceive], a throw here would crash the process on
         * every redelivery of the same message, so failures are logged and
         * yield an empty list (no-op) instead.
         */
        internal fun extractParts(
            intent: Intent,
            receivedAtMs: Long = System.currentTimeMillis(),
        ): List<Part> {
            val messages =
                try {
                    Telephony.Sms.Intents.getMessagesFromIntent(intent)
                } catch (e: Exception) {
                    Diag.e(TAG, "malformed SMS broadcast dropped", e)
                    null
                }
            return messages.orEmpty().mapNotNull { sms ->
                val sender =
                    try {
                        sms?.displayOriginatingAddress
                    } catch (e: Exception) {
                        Diag.e(TAG, "undecodable SMS PDU skipped", e)
                        null
                    } ?: return@mapNotNull null
                Part(
                    sender = sender,
                    body = sms.displayMessageBody.orEmpty(),
                    timestampMs = receivedAtMs,
                    // SmsMessage.getTimestampMillis() is the SERVICE CENTRE
                    // timestamp - when the network says it was sent, not when
                    // it arrived. 0 = not reported = unknown.
                    sentAtMs = sentTimestampOrNull(sms.timestampMillis),
                )
            }
        }

        /**
         * Runs [process] for each merged message, isolating failures: one
         * message that throws (bad parse, database error, notification
         * failure) is logged via [onError] and must never abort the rest of
         * the batch - or escape and crash the process.
         */
        internal suspend fun processIsolating(
            merged: List<Part>,
            onError: (Part, Exception) -> Unit,
            process: suspend (Part) -> Unit,
        ) {
            for (part in merged) {
                try {
                    process(part)
                } catch (e: Exception) {
                    onError(part, e)
                }
            }
        }

        /**
         * Concatenates multipart segments into whole messages, keeping the
         * earliest received AND earliest known sent timestamp of each group
         * (a group whose parts all lack a sent time stays unknown).
         *
         * The platform does not expose the multipart reference number on
         * [android.telephony.SmsMessage], so segments are grouped by sender -
         * but only CONTIGUOUS runs from the same sender are merged. This keeps
         * genuine multipart messages (delivered as adjacent PDUs in one
         * intent) intact while two distinct messages from the same sender that
         * happen to share a broadcast, separated by another sender's part,
         * stay separate rows. Tradeoff: two back-to-back distinct messages
         * from one sender in a single intent are still merged; that is rare
         * and preferable to splitting real multipart messages.
         */
        fun mergeParts(parts: List<Part>): List<Part> {
            val merged = ArrayList<Part>()
            var run = ArrayList<Part>()
            for (part in parts) {
                if (run.isNotEmpty() && run.first().sender != part.sender) {
                    merged += mergeRun(run)
                    run = ArrayList()
                }
                run += part
            }
            if (run.isNotEmpty()) merged += mergeRun(run)
            return merged
        }

        private fun mergeRun(run: List<Part>): Part =
            Part(
                sender = run.first().sender,
                body = run.joinToString(separator = "") { it.body },
                timestampMs = run.minOf { it.timestampMs },
                sentAtMs = run.mapNotNull { it.sentAtMs }.minOrNull(),
            )
    }
}
