package app.jubudu.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.domain.model.InboxPill
import app.jubudu.domain.model.PillIcon
import app.jubudu.ui.inbox.CategoryTabs

/** The vector for a category icon; null for [PillIcon.DEFAULT] (no icon). */
fun PillIcon.vector(): ImageVector? =
    when (this) {
        PillIcon.DEFAULT -> null
        PillIcon.STAR -> Icons.Outlined.Star
        PillIcon.BANK -> Icons.Outlined.AccountBalance
        PillIcon.CART -> Icons.Outlined.ShoppingCart
        PillIcon.PERSON -> Icons.Outlined.Person
        PillIcon.LOCK -> Icons.Outlined.Lock
        PillIcon.WARNING -> Icons.Outlined.Warning
        PillIcon.BELL -> Icons.Outlined.Notifications
        PillIcon.HOME -> Icons.Outlined.Home
        PillIcon.WORK -> Icons.Outlined.Work
        PillIcon.HEART -> Icons.Outlined.FavoriteBorder
        PillIcon.TAG -> Icons.Outlined.LocalOffer
    }

private fun PillIcon.nameRes(): Int =
    when (this) {
        PillIcon.DEFAULT -> R.string.pill_icon_none
        PillIcon.STAR -> R.string.pill_icon_star
        PillIcon.BANK -> R.string.pill_icon_bank
        PillIcon.CART -> R.string.pill_icon_cart
        PillIcon.PERSON -> R.string.pill_icon_person
        PillIcon.LOCK -> R.string.pill_icon_lock
        PillIcon.WARNING -> R.string.pill_icon_warning
        PillIcon.BELL -> R.string.pill_icon_bell
        PillIcon.HOME -> R.string.pill_icon_home
        PillIcon.WORK -> R.string.pill_icon_work
        PillIcon.HEART -> R.string.pill_icon_heart
        PillIcon.TAG -> R.string.pill_icon_tag
    }

/** The name shown for [this]: the user's rename, else the built-in label. */
@Composable
fun InboxPill.displayLabel(names: Map<InboxPill, String>): String = CategoryTabs.displayName(names, this) ?: defaultLabel()

/** Icon picker over the small built-in [PillIcon] set. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PillIconDialog(
    current: PillIcon,
    onPick: (PillIcon) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.category_icon_title)) },
        text = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillIcon.entries.forEach { icon ->
                    val name = stringResource(icon.nameRes())
                    Box(
                        modifier =
                            Modifier
                                .size(48.dp)
                                .semantics {
                                    contentDescription = name
                                    selected = icon == current
                                }.clickable { onPick(icon) },
                        contentAlignment = Alignment.Center,
                    ) {
                        val vector = icon.vector()
                        if (vector != null) {
                            Icon(
                                vector,
                                contentDescription = null,
                                tint =
                                    if (icon == current) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        } else {
                            Text(stringResource(R.string.pill_icon_none_glyph))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Brings the category tab at [index] fully into view once the selection has
 * moved to it - a swipe between categories, a default filter, a tab picked
 * near the edge. A tab already fully visible stays put (no jitter on a tap);
 * otherwise the row scrolls so its previous neighbour leads, keeping one tab
 * of context on the side the user came from.
 */
suspend fun LazyListState.revealTab(index: Int) {
    if (index < 0) return
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
    val fullyVisible =
        item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
    if (!fullyVisible) animateScrollToItem((index - 1).coerceAtLeast(0))
}

/**
 * F22: a horizontal swipe over this element moves to the previous/next
 * category. Observes in the INITIAL pass and never consumes, so lists keep
 * scrolling and rows keep their own gestures; only a long, mostly-horizontal
 * drag counts (see [CategoryTabs.isForwardSwipe]).
 */
fun Modifier.categorySwipe(
    enabled: Boolean,
    onSwipe: (forward: Boolean) -> Unit,
): Modifier =
    if (!enabled) {
        this
    } else {
        composed {
            val threshold = with(LocalDensity.current) { 72.dp.toPx() }
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            pointerInput(threshold, rtl) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var dx = 0f
                    var dy = 0f
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                        val delta = change.positionChange()
                        dx += delta.x
                        dy += delta.y
                        if (!change.pressed) break
                    }
                    CategoryTabs.isForwardSwipe(dx, dy, threshold, rtl)?.let(onSwipe)
                }
            }
        }
    }
