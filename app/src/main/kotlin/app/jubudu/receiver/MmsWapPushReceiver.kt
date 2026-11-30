package app.jubudu.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.diagnostics.DiagField.Companion.id
import app.jubudu.mms.MmsInbound
import app.jubudu.mms.PendingPushStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles `WAP_PUSH_DELIVER` (incoming MMS notification for the default
 * app): the carrier's `m-notification-ind` PDU is parsed, a PENDING message
 * row is stored, and the content download is started (see [MmsInbound]).
 *
 * PRIVACY NOTE: retrieving the MMS content is the app's single deliberate
 * network interaction, and it is performed by the Android platform's MMS
 * service against the carrier's MMSC over the carrier network - that
 * transaction IS the MMS protocol; nothing is sent to any third party and
 * the app itself holds no INTERNET permission.
 *
 * A PDU that fails to parse is dropped (logged content-free): a hostile or
 * corrupt push must never crash the default SMS app.
 */
class MmsWapPushReceiver : BroadcastReceiver() {
    /** Not an `@AndroidEntryPoint`: the raw push is spooled to a file before the Hilt graph is touched (A3). */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun mmsInbound(): MmsInbound
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        // The pushed m-notification-ind bytes ride the standard "data" extra.
        val pdu = intent.getByteArrayExtra("data")
        // FIRST, before any parsing or write - the same trace as
        // SmsReceiver's "deliver received": a push that reached the app but
        // whose process never lived to store it is otherwise invisible.
        Diag.i(
            TAG,
            "wap push received",
            count("pduBytes", pdu?.size ?: -1),
            flag("hasSubscription", intent.hasExtra("subscription")),
        )
        if (pdu == null) {
            // A WAP push with no payload is a platform oddity, not ours -
            // but a "my MMS never arrive" report needs to see it happened.
            Diag.w(TAG, "wap push without pdu", null, flag("hasSubscription", intent.hasExtra("subscription")))
            return
        }
        // The SIM the push arrived on, stamped by the platform exactly as on
        // SMS_DELIVER (same extras, same precedence): the retrieve rides it.
        val subscriptionId = SmsReceiver.extractSubscriptionId { key, def -> intent.getIntExtra(key, def) }
        val receivedAtMs = System.currentTimeMillis()
        val spooled = PendingPushStore.save(context, pdu, receivedAtMs, subscriptionId)
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val mmsInbound = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java).mmsInbound()
                val stored = mmsInbound.onNotification(pdu, timestampMs = receivedAtMs, subscriptionId = subscriptionId)
                // Stored (or unparseable junk): the spool has done its job; a failure above keeps it for the startup retry.
                spooled?.delete()
                if (stored == null) {
                    Diag.w(TAG, "undecodable mms notification dropped", null, count("pduBytes", pdu.size))
                } else {
                    Diag.i(
                        TAG,
                        "mms notification accepted",
                        id("message", stored),
                        count("pduBytes", pdu.size),
                        flag("sim", subscriptionId != null),
                    )
                }
            } catch (e: Exception) {
                // A storage or download-start failure must never crash the
                // process - the default SMS app has to survive every
                // incoming broadcast. Content-free by convention.
                Diag.e(TAG, "incoming mms notification failed", e, count("pduBytes", pdu.size))
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val TAG = "MmsWapPushReceiver"
    }
}
