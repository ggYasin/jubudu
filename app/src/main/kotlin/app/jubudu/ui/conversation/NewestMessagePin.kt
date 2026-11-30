package app.jubudu.ui.conversation

/**
 * Keeps the newest message in view when a row lands at the bottom of the
 * reversed thread list.
 *
 * Why this is needed: the list is `reverseLayout`, index 0 is the newest
 * row. When a new row is INSERTED at index 0, the lazy list keeps the
 * previously first row (by key) where it was, so the new row - for a
 * delayed send the bubble with the progress bar and buttons - ends up below
 * the fold. And the "scroll to bottom" request after Send usually arrives
 * before the paged list has reloaded, so scrolling at that moment lands on
 * the old newest row.
 *
 * Rule: when the newest row changes, scroll to it if a scroll was requested
 * recently (the user just sent or scheduled) or if the list was resting on
 * the newest row when it changed (the user was reading the end). A user who
 * scrolled up to read history is left alone.
 *
 * Pure state machine (no Compose), so the decisions are unit tested.
 */
internal class NewestMessagePin(
    private val requestWindowMs: Long = REQUEST_WINDOW_MS,
) {
    /** The newest row id the list was last seen resting on, or null. */
    private var restingOn: Long? = null
    private var newest: Long? = null
    private var requestedAtMs: Long? = null

    /** A send/schedule asked for the bottom; honoured by the next new row within the window. */
    fun request(nowMs: Long) {
        requestedAtMs = nowMs
    }

    /**
     * The list's resting state changed. [atBottom] is "the newest row is the
     * first visible one at offset 0"; [newestId] the current index-0 row.
     * Leaving the bottom only counts while the newest row is unchanged: right
     * after an insert the list reads "not at bottom" only because the old row
     * moved to index 1, and that must not cancel the pin.
     */
    fun onScrollState(
        atBottom: Boolean,
        newestId: Long?,
    ) {
        if (atBottom) {
            restingOn = newestId
        } else if (newestId == newest) {
            restingOn = null
        }
    }

    /** The index-0 row is now [newestId]. Returns true when the list should scroll to index 0. */
    fun onNewest(
        newestId: Long?,
        nowMs: Long,
    ): Boolean {
        val previous = newest
        newest = newestId
        if (newestId == null || newestId == previous) return false
        val requested = requestedAtMs?.let { nowMs - it in 0..requestWindowMs } == true
        val wasResting = previous != null && restingOn == previous
        if (previous == null) {
            // First page: the list opens at the bottom anyway.
            restingOn = newestId
            return false
        }
        if (requested || wasResting) {
            requestedAtMs = null
            restingOn = newestId
            return true
        }
        return false
    }

    companion object {
        /** Paging reload after a write is well under this; later rows are not "the one just sent". */
        const val REQUEST_WINDOW_MS = 5_000L
    }
}
