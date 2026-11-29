package app.jubudu.ui.common

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import app.jubudu.R

/**
 * Makes a message's time label flip the calendar when tapped (F13), while [enabled].
 *
 * It listens for a plain tap only (`detectTapGestures` with no long-press callback), so a long press on the time still
 * reaches the bubble's own long-press handler (message selection), and in selection mode the caller passes
 * `enabled = false` so the tap keeps toggling selection. A real tap is consumed here, so it does not also expand the
 * bubble. A brief haptic confirms the switch, and the semantics carry a click label so TalkBack announces the action.
 */
@Composable
fun Modifier.calendarSwitchTap(
    enabled: Boolean,
    onTap: () -> Unit,
): Modifier {
    if (!enabled) return this
    val haptics = LocalHapticFeedback.current
    val label = stringResource(R.string.date_tap_switch_click_label)
    val currentOnTap by rememberUpdatedState(onTap)
    return this
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnTap()
                },
            )
        }.semantics {
            onClick(label = label) {
                currentOnTap()
                true
            }
        }
}
