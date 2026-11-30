package app.jubudu

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.jubudu.data.repository.SenderBlocker
import app.jubudu.data.repository.SenderKeyRegionGuard
import app.jubudu.data.repository.UndoManager
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagCrashHandler
import app.jubudu.diagnostics.DiagFileSink
import app.jubudu.diagnostics.DiagLevel
import app.jubudu.shortcuts.ConversationShortcutPublisher
import app.jubudu.sms.SenderRegion
import app.jubudu.work.AutoResortScheduler
import app.jubudu.work.SimBackfillWorker
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * Application entry point.
 *
 * Implements [Configuration.Provider] so WorkManager is initialized on demand with a
 * Hilt-aware worker factory (the default initializer is removed in the manifest).
 */
@HiltAndroidApp
class JubuduApplication :
    Application(),
    Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var undoManager: UndoManager

    @Inject
    lateinit var autoResortScheduler: AutoResortScheduler

    @Inject
    lateinit var iranPackLoader: app.jubudu.data.iranrules.IranPackLoader

    @Inject
    lateinit var messageRepositoryImpl: dagger.Lazy<app.jubudu.data.repository.MessageRepositoryImpl>

    @Inject
    lateinit var senderBlocker: SenderBlocker

    @Inject
    lateinit var mmsInbound: dagger.Lazy<app.jubudu.mms.MmsInbound>

    @Inject
    lateinit var senderKeyRegionGuard: SenderKeyRegionGuard

    @Inject
    lateinit var scheduledSendRecovery: app.jubudu.work.ScheduledSendRecovery

    @Inject
    lateinit var conversationShortcutPublisher: ConversationShortcutPublisher

    @Inject
    lateinit var iranMoneyDisplayBinder: app.jubudu.data.prefs.IranMoneyDisplayBinder

    override fun onCreate() {
        super.onCreate()
        app.jubudu.mms.PendingPushStore.startMs = System.currentTimeMillis()
        installDiagnostics()
        // The region every sender key is computed under (issue #42): from
        // the SIM, before anything normalizes a sender.
        SenderRegion.install(this)
        // Commits any deferred provider deletion that survived process death
        // (a deleted message must never resurrect in other SMS apps) and
        // purges recycle-bin rows past their retention (Settings > Messages).
        undoManager.onAppStart()
        // First cold start of a new app version: re-sort the whole database
        // with the updated rules automatically (Settings → Messages → Sort messages again
        // without the user having to remember it).
        autoResortScheduler.onAppStart()
        // Loads and compiles the Iranian rule pack on a background dispatcher: start-up and the first message never wait for it.
        iranPackLoader.warmInBackground()
        // Toman or Rial for Iranian amounts, from the settings (a no-op for every other currency).
        iranMoneyDisplayBinder.start()
        // Rebuilds the relationship evidence (an earlier code, bank or service message from a sender, or a reply) from the
        // stored messages, chunked and read-only, so Promotions versus Spam is right from the first live message.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            runCatching { messageRepositoryImpl.get().warmRelationship() }
        }
        // Folds legacy block records (the old ui-prefs mirror and per-row
        // flags) into the authoritative settings blocklist - idempotent.
        senderBlocker.onAppStart()
        // A3: raw MMS push notifications that were spooled but never stored are re-ingested.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            runCatching { mmsInbound.get().retryPending(this@JubuduApplication) }
        }
        // Re-keys the threads once when the SIM region changed (or first became
        // known) since the keys were built - off the main thread, idempotent.
        senderKeyRegionGuard.onAppStart()
        // Launcher shortcuts (issue #81): a process-lifetime observer of the
        // inbox's threads keeps the long-press menu equal to the pinned and
        // recent conversations - started here, not in the activity, so a
        // message received in the background (which starts this process)
        // refreshes it too. No-op below API 25.
        conversationShortcutPublisher.start()
        // A force-stop clears every alarm and sends no boot broadcast: re-arm
        // the pending sends here, and fail the delayed ones that are too late.
        scheduledSendRecovery.onAppStart()
        // One-time provider backfills (SIM, then sent time): fill columns on
        // rows imported before the importer read them. Instant no-op once
        // the versioned passes have completed. Off the main thread: the first WorkManager access opens its
        // own database, which would otherwise sit in the start-up path.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            runCatching { SimBackfillWorker.enqueue(this@JubuduApplication) }
        }
    }

    /**
     * In-app diagnostic log (Settings → About → Share diagnostic logs):
     * restores the rotating file into the ring buffer, echoes entries to
     * logcat for developers, and hooks uncaught exceptions - chaining to the
     * platform's handler, so a crash is still a crash. First thing in
     * onCreate so a failure in the start-up work below is captured too.
     */
    private fun installDiagnostics() {
        Diag.mirror = { level, tag, line, error ->
            when (level) {
                DiagLevel.DEBUG -> Log.d(tag, line)
                DiagLevel.INFO -> Log.i(tag, line)
                DiagLevel.WARN -> Log.w(tag, line, error)
                DiagLevel.ERROR -> Log.e(tag, line, error)
            }
        }
        Diag.install(DiagFileSink(File(filesDir, "diagnostics")))
        DiagCrashHandler.install()
        Diag.i("App", "process start")
    }

    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setWorkerFactory(workerFactory)
                .build()
}
