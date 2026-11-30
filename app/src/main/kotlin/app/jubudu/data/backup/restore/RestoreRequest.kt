package app.jubudu.data.backup.restore

/**
 * What a restore worker is asked to restore: file names inside the chosen backup folder ([treeUri]) or document uris of
 * files the user picked. Plain strings, so it travels in WorkManager's input data.
 */
data class RestoreRequest(
    val label: String,
    val kind: BackupFileKind,
    val treeUri: String? = null,
    val mainName: String? = null,
    val mainUri: String? = null,
    val extrasName: String? = null,
    val extrasUri: String? = null,
    val dataName: String? = null,
    val dataUri: String? = null,
)

/** Starts a restore in the background so that leaving the screen does not stop it. */
fun interface RestoreLauncher {
    /** False when a restore is already running (nothing was started). */
    fun start(request: RestoreRequest): Boolean
}

/** What the restore screen needs of the restorer (a seam for tests): the mode and the read-only dry run. */
interface RestoreEngine {
    fun currentMode(): RestoreMode

    suspend fun dryRun(
        source: RestoreSource,
        onProgress: suspend (RestoreProgress) -> Unit = {},
    ): RestoreReport
}

/** What [app.jubudu.work.RestoreWorker] needs of the restorer: the real run (a seam for tests). */
interface RestoreRunner {
    suspend fun restore(
        source: RestoreSource,
        nowMs: Long = System.currentTimeMillis(),
        onProgress: suspend (RestoreProgress) -> Unit = {},
    ): RestoreReport
}
