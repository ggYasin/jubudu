package app.jubudu.ui.conversation

import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.DelayedSendDelay

/**
 * F20: telling a delayed send that is still waiting out its delay (the
 * pending bubble with the bar, "Send now" and "Cancel") from a message the
 * user scheduled for a planned time.
 *
 * Both are the same durable SCHEDULED row (no schema change), so the
 * distinction is time: a delayed send's fire time is at most the longest
 * delay in the menu away, a planned schedule is minutes or more away. A
 * delayed row whose alarm is a moment late still shows as pending until it
 * flips to Sending.
 */
object PendingSend {
    /** The longest delay the menu offers, plus a second of slack for alarm skew. */
    val WINDOW_MS: Long = DelayedSendDelay.entries.maxOf { it.millis } + 1_000L

    /** Whether [message] is a delayed send still waiting, as of [nowMs]. */
    fun isPending(
        message: MessageEntity?,
        nowMs: Long,
    ): Boolean {
        if (message == null || !message.isOutgoing || message.deliveryStatus != DeliveryStatus.SCHEDULED) return false
        val at = message.scheduledAt ?: return false
        return at - nowMs <= WINDOW_MS
    }

    /** Whole seconds left (rounded up, never below zero). */
    fun secondsLeft(
        scheduledAtMs: Long,
        nowMs: Long,
    ): Int = ((scheduledAtMs - nowMs + 999L) / 1000L).coerceAtLeast(0L).toInt()

    /**
     * Bar fill from 0 to 1. The total is the delay the user picked, but never
     * less than what is left (a delay changed after sending must not read as
     * negative progress).
     */
    fun progress(
        scheduledAtMs: Long,
        nowMs: Long,
        totalMs: Long,
    ): Float {
        val left = (scheduledAtMs - nowMs).coerceAtLeast(0L)
        val total = maxOf(totalMs, left).coerceAtLeast(1L)
        return (1f - left.toFloat() / total).coerceIn(0f, 1f)
    }
}
