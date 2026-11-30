package app.jubudu.domain.delivery

/** What the code popup card shows. */
data class CodePopupCard(
    val messageId: Long,
    val threadId: Long,
    val sender: String,
    val code: String,
)

/**
 * The pure state of the code popup: at most one card, replaced by a newer code, closed after
 * [timeoutMs] counted from the moment it was shown (touching the card does not extend it).
 */
class CodePopupState(
    private val timeoutMs: Long = AUTO_DISMISS_MS,
) {
    var current: CodePopupCard? = null
        private set
    private var deadlineMs = 0L

    /** Shows [card] now; returns the card it replaced, or null when none was showing. */
    fun show(
        card: CodePopupCard,
        nowMs: Long,
    ): CodePopupCard? {
        val replaced = current
        current = card
        deadlineMs = nowMs + timeoutMs
        return replaced
    }

    /** Milliseconds until the card closes, 0 when it is due or nothing shows. */
    fun remainingMs(nowMs: Long): Long = if (current == null) 0L else (deadlineMs - nowMs).coerceAtLeast(0L)

    /** Closes the card if its time is up; true when it did. */
    fun expireIfDue(nowMs: Long): Boolean {
        if (current == null || nowMs < deadlineMs) return false
        current = null
        return true
    }

    fun dismiss() {
        current = null
    }

    companion object {
        const val AUTO_DISMISS_MS = 30_000L
    }
}
