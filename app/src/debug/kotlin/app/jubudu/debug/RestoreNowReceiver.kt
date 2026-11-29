package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.data.backup.restore.RestoreSource
import app.jubudu.data.backup.restore.XmlBackupRestorer
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Debug builds only, for the EMULATOR test of restore (guarded by the DUMP permission in the debug manifest):
 *
 * - `HASH`: logs `db-hash count=<n> h0=.. h1=.. h2=.. h3=..` (tag RestoreNow): the number of messages in the
 *   APP database and a SHA-256 over their sorted (date, address, body);
 * - `WIPE`: empties the APP database only (`clearAllTables`). It never touches the phone's SMS store, and it only
 *   exists in debug builds, which run on the emulator;
 * - `RESTORE`: restores the newest backup in `files/debug-backup-worker` (XML, extras and data file) and logs
 *   `restore-now done added=<n> ...`.
 */
class RestoreNowReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun restorer(): XmlBackupRestorer

        fun database(): JubuduDatabase

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action ?: return
        if (action !in ACTIONS) return
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        val pending = goAsync()
        entry.scope().launch {
            try {
                withContext(Dispatchers.IO) {
                    when (action) {
                        ACTION_HASH -> {
                            hash(entry.database())
                        }

                        ACTION_WIPE -> {
                            wipe(entry.database(), intent)
                        }

                        else -> {
                            restore(context, entry.restorer())
                        }
                    }
                }
            } catch (e: Exception) {
                Diag.e(TAG, "restore-now failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * Empties the APP database. Refuses unless this is an EMULATOR and the caller passes `--es confirm
     * WIPE_APP_DB`; a physical device is refused, default SMS app or not. Never touches the phone's store.
     */
    private fun wipe(
        db: JubuduDatabase,
        intent: Intent,
    ) {
        val allowed = WipeGuard.allowed(isEmulator(), intent.getStringExtra("confirm"))
        if (!allowed) {
            Diag.w(TAG, "wipe refused: not an emulator, or not confirmed")
            return
        }
        db.clearAllTables()
        Diag.i(TAG, "wipe done")
    }

    private fun isEmulator(): Boolean =
        WipeGuard.looksLikeEmulator(
            Build.FINGERPRINT,
            Build.HARDWARE,
            Build.PRODUCT,
            systemProperty("ro.kernel.qemu"),
            systemProperty("ro.boot.qemu"),
        )

    private fun systemProperty(name: String): String? =
        try {
            Class
                .forName("android.os.SystemProperties")
                .getMethod("get", String::class.java)
                .invoke(null, name) as? String
        } catch (_: Exception) {
            null
        }

    private suspend fun hash(db: JubuduDatabase) {
        val rows =
            db
                .messageDao()
                .getAll()
                .map { "${it.timestamp}|${it.sender}|${it.body}" }
                .sorted()
        val md = MessageDigest.getInstance("SHA-256")
        rows.forEach { md.update(it.toByteArray(Charsets.UTF_8)) }
        val d = md.digest()

        fun part(i: Int) = d.copyOfRange(i * 4, i * 4 + 4).fold(0L) { acc, b -> acc shl 8 or (b.toLong() and 0xFF) }
        Diag.i(
            TAG,
            "db-hash",
            count("count", rows.size),
            count("h0", part(0)),
            count("h1", part(1)),
            count("h2", part(2)),
            count("h3", part(3)),
        )
    }

    private suspend fun restore(
        context: Context,
        restorer: XmlBackupRestorer,
    ) {
        val dir = File(context.filesDir, BackupNowReceiver.WORKER_DIRECTORY)
        val xml =
            dir
                .list()
                .orEmpty()
                .filter { BackupFileNames.xmlBaseOf(it) != null }
                .maxOrNull() ?: error("no backup in $dir")
        val base = BackupFileNames.xmlBaseOf(xml)!!
        val extras = File(dir, BackupFileNames.extrasFile(base)).takeIf { it.isFile }
        val data = File(dir, BackupFileNames.dataFor(xml)).takeIf { it.isFile }
        val source =
            RestoreSource(
                label = xml,
                openXml = { File(dir, xml).inputStream() },
                openExtras = extras?.let { { it.inputStream() } },
                openData = data?.let { { it.inputStream() } },
            )
        val report = restorer.restore(source)
        Diag.i(
            TAG,
            "restore-now done",
            count("added", report.added),
            count("present", report.alreadyPresent),
            count("problems", report.withProblems),
            count("phoneStore", report.writtenToPhoneStore),
        )
    }

    /** The wipe decision, pure so it can be tested without a device. */
    object WipeGuard {
        const val CONFIRM = "WIPE_APP_DB"

        fun looksLikeEmulator(
            fingerprint: String?,
            hardware: String?,
            product: String?,
            qemu: String?,
            bootQemu: String?,
        ): Boolean =
            qemu == "1" || bootQemu == "1" ||
                hardware in setOf("ranchu", "goldfish") ||
                (fingerprint?.startsWith("generic") == true) ||
                (product?.contains("sdk_gphone") == true) || (product?.contains("emulator") == true)

        /**
         * Only an emulator, and only with the confirmation. A physical device is refused whether or not the app is its
         * default SMS app (the daily phone must never lose its app data to one stray broadcast).
         */
        fun allowed(
            emulator: Boolean,
            confirm: String?,
        ): Boolean = emulator && confirm == CONFIRM
    }

    companion object {
        const val ACTION_HASH = "app.jubudu.debug.RESTORE_HASH"
        const val ACTION_WIPE = "app.jubudu.debug.RESTORE_WIPE_APP_DB"
        const val ACTION_RESTORE = "app.jubudu.debug.RESTORE_NOW"
        private val ACTIONS = setOf(ACTION_HASH, ACTION_WIPE, ACTION_RESTORE)
        private const val TAG = "RestoreNow"
    }
}
