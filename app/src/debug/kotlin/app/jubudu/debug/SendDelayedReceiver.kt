package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.domain.model.DelayedSendDelay
import app.jubudu.sms.OutgoingSendDispatcher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Debug builds only (F20 emulator scenario, scripts/ci/emulator_sms_test.sh). Drives the delayed send
 * through the same [OutgoingSendDispatcher] the conversation uses, without a UI:
 * `SEND_DELAYED` turns the delay on (5 seconds) and sends `--es dest <number> --es body_b64 <base64>`;
 * `CANCEL_LAST` cancels the last pending send (nothing is sent); `NOW_LAST` sends it at once. Each step logs
 * a line with tag SendDelayed (ids and counts only, never message text). The previous delay settings are put
 * back after CANCEL_LAST / NOW_LAST. Guarded by the DUMP permission.
 */
class SendDelayedReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun dispatcher(): OutgoingSendDispatcher

        fun settings(): SettingsRepository

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        val pending = goAsync()
        entry.scope().launch {
            try {
                when (intent.action) {
                    ACTION_SEND -> {
                        val dest = requireNotNull(intent.getStringExtra("dest"))
                        val body = String(Base64.decode(requireNotNull(intent.getStringExtra("body_b64")), Base64.DEFAULT), Charsets.UTF_8)
                        if (previous == null) {
                            previous = entry.settings().delayedSendEnabled.first() to entry.settings().delayedSendDelay.first()
                        }
                        entry.settings().setDelayedSendDelay(DelayedSendDelay.SECONDS_5)
                        entry.settings().setDelayedSendEnabled(true)
                        val outcome = entry.dispatcher().send(dest, body, emptyList(), null)
                        lastId = outcome.messageId
                        val delayed = outcome is OutgoingSendDispatcher.Outcome.Delayed
                        Diag.i(TAG, "send-delayed pending", count("delayed", if (delayed) 1 else 0))
                    }

                    ACTION_CANCEL -> {
                        val restored = entry.dispatcher().cancelDelayed(lastId)
                        restoreSettings(entry.settings())
                        Diag.i(TAG, "send-delayed cancelled", count("restored", if (restored != null) 1 else 0))
                    }

                    ACTION_NOW -> {
                        entry.dispatcher().sendDelayedNow(lastId)
                        restoreSettings(entry.settings())
                        Diag.i(TAG, "send-delayed sent-now")
                    }
                }
            } catch (e: Exception) {
                Diag.e(TAG, "send-delayed failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun restoreSettings(settings: SettingsRepository) {
        previous?.let { (enabled, delay) ->
            settings.setDelayedSendEnabled(enabled)
            settings.setDelayedSendDelay(delay)
        }
        previous = null
    }

    companion object {
        const val ACTION_SEND = "app.jubudu.debug.SEND_DELAYED"
        const val ACTION_CANCEL = "app.jubudu.debug.CANCEL_LAST"
        const val ACTION_NOW = "app.jubudu.debug.NOW_LAST"
        private const val TAG = "SendDelayed"

        @Volatile private var lastId: Long = -1L

        /** The delay settings before the scenario turned them on, put back afterwards. */
        @Volatile private var previous: Pair<Boolean, DelayedSendDelay>? = null
    }
}
