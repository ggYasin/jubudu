package app.jubudu.domain.model

/** Row density of the conversation list (F21). */
enum class ListDensity { COMFORTABLE, COMPACT }

/** How the time on a list row is written (F21). */
enum class RowTimeStyle { RELATIVE, CLOCK }

/**
 * The user's view options for the conversation list and conversation screen
 * (F21). Defaults keep the pre-F21 look; only [highlight] is new behaviour.
 */
data class ViewOptions(
    val density: ListDensity = ListDensity.COMFORTABLE,
    /** 1 or 2; [ListDensity.COMPACT] forces 1 (see [RowStyle]). */
    val previewLines: Int = 2,
    val showAvatars: Boolean = true,
    val showCategoryTag: Boolean = true,
    /** Bold amounts and verification codes in list previews and bubbles. */
    val highlight: Boolean = true,
    val timeStyle: RowTimeStyle = RowTimeStyle.RELATIVE,
) {
    /** The concrete row measurements these options produce. */
    fun rowStyle(): RowStyle {
        val compact = density == ListDensity.COMPACT
        return RowStyle(
            previewMaxLines = if (compact) 1 else previewLines.coerceIn(1, 2),
            avatarSizeDp = if (compact) 32 else 40,
            showAvatar = showAvatars,
            showCategoryTag = showCategoryTag,
            highlight = highlight,
            clockTime = timeStyle == RowTimeStyle.CLOCK,
        )
    }
}

/** What a list row needs to draw itself; produced only by [ViewOptions.rowStyle]. */
data class RowStyle(
    val previewMaxLines: Int,
    val avatarSizeDp: Int,
    val showAvatar: Boolean,
    val showCategoryTag: Boolean,
    val highlight: Boolean,
    val clockTime: Boolean,
)
