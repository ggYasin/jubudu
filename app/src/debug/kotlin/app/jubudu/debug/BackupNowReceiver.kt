package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.work.WorkManager
import app.jubudu.data.backup.BackupExportException
import app.jubudu.data.backup.BackupOptions
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.domain.model.BackupKeep
import app.jubudu.ui.common.UiPrefs
import app.jubudu.work.BackupWorker
import app.jubudu.work.DirectoryBackupDocumentStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug builds only. `adb shell am broadcast -n app.jubudu.debug/app.jubudu.debug.BackupNowReceiver
 * -a app.jubudu.debug.BACKUP_NOW` runs one manual XML backup into `files/debug-backup` of the
 * app (no folder picker needed) and logs `backup-now done count=<n>` (tag BackupNow) or
 * `backup-now failed`. The emulator script pulls the file with `adb exec-out run-as` and checks
 * it. Guarded by the DUMP permission in the debug manifest.
 */
class BackupNowReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun exporter(): XmlBackupExporter

        fun uiPrefs(): UiPrefs

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        if (intent.action == ACTION_WORKER) {
            // The REAL path of "Back up now": the manual BackupWorker (expedited, foreground service) writing into
            // a folder in the app's files. The worker logs "backup finished" (tag BackupWorker) when done.
            val pending = goAsync()
            entry.scope().launch {
                try {
                    val dir = File(context.filesDir, WORKER_DIRECTORY).apply { mkdirs() }
                    entry.uiPrefs().setBackupDirectoryUri(dir.toUri().toString())
                    BackupWorker.enqueueManual(WorkManager.getInstance(context.applicationContext))
                    Diag.i(TAG, "backup-worker enqueued")
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (intent.action != ACTION) return
        val store = DirectoryBackupDocumentStore(File(context.filesDir, DIRECTORY))
        val pending = goAsync()
        entry.scope().launch {
            try {
                val outcome = entry.exporter().export(store, BackupOptions(), BackupKeep.DEFAULT)
                Diag.i(TAG, "backup-now done", count("messages", outcome.messages))
            } catch (e: BackupExportException) {
                Diag.e(TAG, "backup-now failed", e)
            } catch (e: Exception) {
                Diag.e(TAG, "backup-now failed unexpectedly", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "app.jubudu.debug.BACKUP_NOW"
        const val ACTION_WORKER = "app.jubudu.debug.BACKUP_NOW_WORKER"
        const val DIRECTORY = "debug-backup"
        const val WORKER_DIRECTORY = "debug-backup-worker"
        private const val TAG = "BackupNow"
    }
}
