package app.jubudu.work

/**
 * Lets an action through at most once per [intervalMs]; the first call always passes. Used to throttle per-page work
 * of long bulk runs (progress notifications, WorkManager progress, durable checkpoints) to about once a second.
 * Pure: the caller passes a monotonic clock reading. Not thread-safe (one loop owns it).
 */
class IntervalGate(
    private val intervalMs: Long,
) {
    private var lastPassMs: Long? = null

    /** True when the action may run now (and records [nowMs] as the last pass). */
    fun tryPass(nowMs: Long): Boolean {
        val last = lastPassMs
        if (last != null && nowMs - last < intervalMs) return false
        lastPassMs = nowMs
        return true
    }
}
