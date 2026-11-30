package app.jubudu.data.backup.restore

/**
 * Process-wide exclusion between a restore and the other long database jobs (the message import and
 * the backup). A restore is EXCLUSIVE: it cannot start while an import or a backup runs, and none of
 * them can start while a restore runs. Imports and backups may overlap each other, as before.
 *
 * It lives in memory on purpose: it survives leaving the restore screen (the restore runs in a worker,
 * in this process) and it cannot get stuck after a crash (it starts free).
 */
object DataOperationLock {
    enum class Kind { RESTORE, IMPORT, BACKUP }

    private var restoreActive = false
    private val shared = HashMap<Kind, Int>()

    /** Takes the restore slot; false when a restore, an import or a backup is running. */
    @Synchronized
    fun tryAcquireRestore(): Boolean {
        if (restoreActive || shared.values.any { it > 0 }) return false
        restoreActive = true
        return true
    }

    @Synchronized
    fun releaseRestore() {
        restoreActive = false
    }

    /** Takes an import or backup slot; false while a restore runs. */
    @Synchronized
    fun tryAcquireShared(kind: Kind): Boolean {
        require(kind != Kind.RESTORE)
        if (restoreActive) return false
        shared[kind] = (shared[kind] ?: 0) + 1
        return true
    }

    @Synchronized
    fun releaseShared(kind: Kind) {
        shared[kind] = ((shared[kind] ?: 0) - 1).coerceAtLeast(0)
    }

    /** An import was asked for while a restore ran: it returned without spending a retry, the restore starts it when it ends. */
    @Volatile
    var importWaiting: Boolean = false

    /** True once (and forgets) when an import is waiting for the restore to end. */
    @Synchronized
    fun takeImportWaiting(): Boolean = importWaiting.also { importWaiting = false }

    @Synchronized
    fun restoreRunning(): Boolean = restoreActive

    /** Which kind blocks a restore right now (an import or a backup), or null. */
    @Synchronized
    fun blockingKind(): Kind? = shared.entries.firstOrNull { it.value > 0 }?.key

    /** Test hook: forget everything. */
    @Synchronized
    fun reset() {
        restoreActive = false
        importWaiting = false
        shared.clear()
    }
}
