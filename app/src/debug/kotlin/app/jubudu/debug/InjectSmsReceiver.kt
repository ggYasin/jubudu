package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.receiver.SmsReceiver.Part
import app.jubudu.sms.IncomingSmsPipeline
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Debug builds only. `adb shell am broadcast -a app.jubudu.debug.INJECT_SMS`
 * with extras `sender` / `sender_b64`, `body` (or `body_b64`, UTF-8 base64) and
 * `write_provider` (default false) and `no_provider_write` (true wins) hands one message to [IncomingSmsPipeline],
 * the same path a real `SMS_DELIVER` takes. Guarded by the DUMP permission in
 * the debug manifest. Never logs the sender or the body.
 */
class InjectSmsReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun pipeline(): IncomingSmsPipeline

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION) return
        val sender = text(intent, "sender")
        val body = text(intent, "body")
        if (sender == null || body == null) {
            Diag.w(TAG, "inject ignored: sender or body missing")
            return
        }
        // Either `write_provider=false` (the default) or `no_provider_write=true`
        // means: do not write to the phone's SMS store.
        val writeProvider =
            intent.getBooleanExtra("write_provider", false) &&
                !intent.getBooleanExtra("no_provider_write", false)
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        val pending = goAsync()
        entry.scope().launch {
            try {
                Diag.i(TAG, "inject received", flag("writeProvider", writeProvider))
                val part = Part(sender, body, System.currentTimeMillis())
                entry.pipeline().deliver(part, subscriptionId = null, writeProvider = writeProvider)
            } catch (e: Exception) {
                Diag.e(TAG, "inject failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /** Extra [key] as plain text, or from `<key>_b64` (UTF-8 base64); null when missing or undecodable. */
    private fun text(
        intent: Intent,
        key: String,
    ): String? {
        val encoded = intent.getStringExtra("${key}_b64")
        if (encoded == null) return intent.getStringExtra(key)
        val decoded = runCatching { String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8) }
        if (decoded.isFailure) Diag.w(TAG, "inject ignored: undecodable base64 extra")
        return decoded.getOrNull()
    }

    private companion object {
        const val ACTION = "app.jubudu.debug.INJECT_SMS"
        const val TAG = "InjectSms"
    }
}
