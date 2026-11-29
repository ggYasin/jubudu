package app.jubudu.sms

import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.DelayedSendDelay

/**
 * F20: telling a delayed send that is still waiting out its delay (the
 * pending bubble with the bar, "Send now" and "Cancel") from a message the
 * user scheduled for a planned time.
 *
 * Both are the same durable SCHEDULED row (no schema change). A delayed send
 * is marked EXPLICITLY when it is created: the reserved pseudo rule id
 * [MARKER] in `matchedRuleId` (a column outgoing rows never otherwise use;
 * the claim at send time clears it). Nothing here depends on the clock: a
 * message scheduled seconds ahead is a scheduled message, and a pending send
 * stays pending whatever the clock does.
 */
object PendingSend {
    /** Reserved `matchedRuleId` value of an outgoing SCHEDULED row that is a delayed send. */
    const val MARKER = "@delayed-send"

    /**
     * How late an overdue pending send may still be sent (phone off, app
     * stopped). Later than this it becomes FAILED with Retry instead of going
     * out hours after the user could have cancelled it.
     */
    const val GRACE_MS: Long = 2L * 60 * 1000

    /** The longest delay the menu offers: no legitimate pending send is further away than this. */
    val MAX_DELAY_MS: Long = DelayedSendDelay.entries.maxOf { it.millis }

    /** Whether [message] is a delayed send still waiting. */
    fun isPending(message: MessageEntity?): Boolean =
        message != null &&
            message.isOutgoing &&
            message.deliveryStatus == DeliveryStatus.SCHEDULED &&
            message.matchedRuleId == MARKER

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
