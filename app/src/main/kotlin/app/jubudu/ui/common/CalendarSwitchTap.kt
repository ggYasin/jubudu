package app.jubudu.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import app.jubudu.R

/**
 * Makes a message's time label flip the calendar when tapped (F13), while [enabled].
 *
 * The label sits inside the bubble, whose own `combinedClickable` handles tap (details) and long press (selection).
 * A child pointer handler consumes the press before the parent sees it, so this modifier is itself a
 * `combinedClickable` that forwards a LONG press to [onLongPress] (the bubble's long-press handler): a long press
 * that starts on the time still selects the message. In selection mode the caller passes `enabled = false`, so the
 * tap keeps toggling selection. A brief haptic confirms the switch, and the click label is announced by TalkBack.
 * The label is a tiny touch target, so the bubble also exposes the switch as a custom accessibility action
 * ([calendarSwitchAction]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.calendarSwitchTap(
    enabled: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit = {},
    longPressLabel: String? = null,
): Modifier {
    if (!enabled) return this
    val haptics = LocalHapticFeedback.current
    val label = stringResource(R.string.date_tap_switch_click_label)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    return this.combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClickLabel = label,
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            currentOnTap()
        },
        onLongClickLabel = longPressLabel,
        onLongClick = { currentOnLongPress() },
    )
}

/** The "Switch calendar" accessibility action for the bubble, so screen-reader users need not hit the small label. */
@Composable
fun Modifier.calendarSwitchAction(
    enabled: Boolean,
    onTap: () -> Unit,
): Modifier {
    if (!enabled) return this
    val label = stringResource(R.string.date_tap_switch_click_label)
    val currentOnTap by rememberUpdatedState(onTap)
    return this.semantics {
        customActions =
            listOf(
                CustomAccessibilityAction(label) {
                    currentOnTap()
                    true
                },
            )
    }
}
