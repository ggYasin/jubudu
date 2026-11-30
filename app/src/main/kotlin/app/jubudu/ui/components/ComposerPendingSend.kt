package app.jubudu.ui.components

import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.sms.PendingSend
import kotlinx.coroutines.delay

/**
 * F20, Textra-style delayed send: while the conversation has delayed sends
 * waiting, the composer itself carries the countdown - its background fills
 * with the accent colour from the start edge over the delay, an Undo (X)
 * button sits above Send, the field is read-only, and Send means "send
 * now". The bubble in the list stays a plain pending bubble.
 *
 * [fireAtMs] is when the whole batch will have gone; [totalMs] the delay the
 * fill spans.
 */
@Immutable
class ComposerPendingSend(
    val fireAtMs: Long,
    val totalMs: Long,
    val onUndo: () -> Unit,
    val onSendNow: () -> Unit,
)

/**
 * The clock for the fill and the seconds left: re-read about four times a
 * second, once a second with system animations off (reduced motion).
 */
@Composable
internal fun rememberPendingNow(
    fireAtMs: Long,
    nowProvider: () -> Long = System::currentTimeMillis,
): Long {
    val context = LocalContext.current
    val reducedMotion =
        remember(context) {
            runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }.getOrDefault(false)
        }
    var now by remember { mutableLongStateOf(nowProvider()) }
    LaunchedEffect(fireAtMs, reducedMotion) {
        while (true) {
            now = nowProvider()
            delay(if (reducedMotion) 1_000L else 250L)
        }
    }
    return now
}

/** Paints [progress] (0..1) of the area from the START edge (right in right-to-left layouts). */
internal fun Modifier.pendingFill(
    progress: Float,
    color: Color,
): Modifier =
    drawBehind {
        val width = size.width * progress.coerceIn(0f, 1f)
        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
        drawRect(color = color, topLeft = Offset(left, 0f), size = Size(width, size.height))
    }

/**
 * The line above the field while a delayed send waits: "Sending in N s"
 * and the round Undo button (spoken as "Cancel sending this message and edit it").
 */
@Composable
internal fun PendingUndoRow(
    secondsLeft: Int,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label =
        if (secondsLeft <= 0) {
            stringResource(R.string.delayed_send_bar_sending)
        } else {
            pluralStringResource(R.plurals.delayed_send_bar_label, secondsLeft, secondsLeft)
        }
    Row(
        modifier = modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        FilledIconButton(onClick = onUndo, modifier = Modifier.size(40.dp)) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = stringResource(R.string.delayed_send_bar_cancel_description),
            )
        }
    }
}

/** Seconds left and fill for [pending] at [nowMs] (pure; the composer's single source). */
internal fun pendingSecondsAndProgress(
    pending: ComposerPendingSend,
    nowMs: Long,
): Pair<Int, Float> =
    PendingSend.secondsLeft(pending.fireAtMs, nowMs) to PendingSend.progress(pending.fireAtMs, nowMs, pending.totalMs)
