package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.jubudu.data.backup.BackupExportException
import app.jubudu.data.backup.BackupOptions
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.domain.model.BackupKeep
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

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION) return
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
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
        const val DIRECTORY = "debug-backup"
        private const val TAG = "BackupNow"
    }
}
