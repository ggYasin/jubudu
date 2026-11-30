package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.domain.model.Category
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Debug builds only (F1 speed measurement, scripts/ci/emulator_perf.sh).
 * `adb shell am broadcast -n app.jubudu.debug/app.jubudu.debug.PerfSeedReceiver -a app.jubudu.debug.PERF_SEED --ei count 10000`
 * marks onboarding done and inserts `count` invented messages straight into the app database (no
 * categorizer, no provider write), about 5 messages per conversation. Logs `perf seed done` (tag PerfSeed).
 * Senders use the fake range +989000000001 upward and invented alphanumeric names.
 */
class PerfSeedReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun messages(): MessageDao

        fun settings(): SettingsRepository

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION) return
        val count = intent.getIntExtra("count", 10_000).coerceIn(1, 200_000)
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        val pending = goAsync()
        entry.scope().launch {
            try {
                entry.settings().setOnboardingComplete(true)
                val now = System.currentTimeMillis()
                val categories = listOf(Category.PERSONAL, Category.PROMOTIONAL, Category.IMPORTANT, Category.OTP, Category.UNKNOWN)
                var i = 0
                while (i < count) {
                    val batch =
                        (i until minOf(count, i + CHUNK)).map { n ->
                            val thread = (n / PER_THREAD).toLong() + 1
                            val sender = if (thread % 10 == 0L) "SHOP${thread % 97}" else "+98900" + "%07d".format(thread)
                            MessageEntity(
                                threadId = thread,
                                sender = sender,
                                normalizedSender = sender,
                                body = "Invented message $n for the speed measurement, a few words long to look like real text.",
                                timestamp = now - (count - n) * 60_000L,
                                category = categories[(thread % categories.size).toInt()],
                            )
                        }
                    entry.messages().insertAll(batch)
                    i += CHUNK
                }
                Diag.i(TAG, "perf seed done")
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val ACTION = "app.jubudu.debug.PERF_SEED"
        const val TAG = "PerfSeed"
        const val CHUNK = 1_000
        const val PER_THREAD = 5
    }
}
