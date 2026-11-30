package app.jubudu.ui.inbox

import app.jubudu.domain.model.InboxPill
import app.jubudu.ui.settings.movedPill

/**
 * Pure state logic of the category tabs (F27) and swiping between them
 * (F22); the Compose code is a thin shell over these.
 */
object CategoryTabs {
    /**
     * [ordered] with [pill] moved one VISIBLE step ([delta] -1 left, +1 right):
     * it swaps places with its nearest visible neighbour, hidden pills stay
     * where they are relative to the others. Unchanged at an edge or when
     * [pill] is hidden.
     */
    fun moveAmongVisible(
        ordered: List<InboxPill>,
        hidden: Set<InboxPill>,
        pill: InboxPill,
        delta: Int,
    ): List<InboxPill> {
        val visible = ordered.filterNot { it in hidden }
        val at = visible.indexOf(pill)
        val neighbour = visible.getOrNull(at + delta)
        if (at < 0 || neighbour == null) return ordered
        return movedPill(ordered, ordered.indexOf(pill), ordered.indexOf(neighbour))
    }

    fun canMove(
        ordered: List<InboxPill>,
        hidden: Set<InboxPill>,
        pill: InboxPill,
        delta: Int,
    ): Boolean = moveAmongVisible(ordered, hidden, pill, delta) != ordered

    /** The order after toggling visibility is independent of order: just the new hidden set. */
    fun toggleHidden(
        hidden: Set<InboxPill>,
        pill: InboxPill,
    ): Set<InboxPill> = if (pill in hidden) hidden - pill else hidden + pill

    /** Display name: the user's rename, else null (caller falls back to the built-in name). */
    fun displayName(
        labels: Map<InboxPill, String>,
        pill: InboxPill,
    ): String? = labels[pill]?.takeIf { it.isNotBlank() }

    /**
     * Where a swipe lands. The sequence is "All messages" (no pill, null) then
     * the [visible] pills; no wrap-around. Returns null when there is nowhere
     * to go, otherwise a one-element result holding the target pill (itself
     * null for All).
     */
    fun swipeTarget(
        visible: List<InboxPill>,
        current: InboxPill?,
        forward: Boolean,
    ): SwipeLanding? {
        val sequence: List<InboxPill?> = listOf<InboxPill?>(null) + visible
        val at = sequence.indexOf(current).takeIf { it >= 0 } ?: 0
        val to = at + if (forward) 1 else -1
        if (to !in sequence.indices) return null
        return SwipeLanding(sequence[to])
    }

    /**
     * Whether a finished horizontal drag of ([dx], [dy]) pixels is a category
     * swipe: mostly horizontal and longer than [threshold]. true = toward the
     * NEXT category (finger moves toward the start edge: left in LTR, right
     * in RTL); null = not a category swipe.
     */
    fun isForwardSwipe(
        dx: Float,
        dy: Float,
        threshold: Float,
        rtl: Boolean,
    ): Boolean? {
        if (kotlin.math.abs(dx) < threshold || kotlin.math.abs(dx) < 2f * kotlin.math.abs(dy)) return null
        return (dx < 0f) != rtl
    }
}

data class SwipeLanding(
    val pill: InboxPill?,
)
