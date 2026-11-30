package app.jubudu.ui.conversation

import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.sms.PendingSend
import kotlinx.coroutines.delay

/**
 * F20: the stateful bar of a pending (delayed) send. It re-reads the clock
 * about four times a second - once a second when the system animations are
 * off (reduced motion) - and hands [PendingSendBar] the seconds left and the
 * fill. The bar never animates between ticks, so there is no motion to
 * reduce beyond that step rate.
 */
@Composable
internal fun PendingSendBubbleBar(
    scheduledAtMs: Long,
    totalMs: Long,
    onSendNow: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    nowProvider: () -> Long = System::currentTimeMillis,
) {
    val context = LocalContext.current
    val reducedMotion =
        remember(context) {
            runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }.getOrDefault(false)
        }
    var now by remember { mutableLongStateOf(nowProvider()) }
    LaunchedEffect(scheduledAtMs, reducedMotion) {
        while (true) {
            now = nowProvider()
            delay(if (reducedMotion) 1_000L else 250L)
        }
    }
    PendingSendBar(
        secondsLeft = PendingSend.secondsLeft(scheduledAtMs, now),
        progress = PendingSend.progress(scheduledAtMs, now, totalMs),
        onSendNow = onSendNow,
        onCancel = onCancel,
        modifier = modifier,
    )
}

/**
 * Stateless pending bar: a line saying how long is left, the filling bar
 * (with a spoken text alternative carrying the seconds left) and the two
 * actions. Both actions are ordinary buttons, so keyboard focus, switch
 * access and screen readers reach them.
 */
@Composable
internal fun PendingSendBar(
    secondsLeft: Int,
    progress: Float,
    onSendNow: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label =
        if (secondsLeft <= 0) {
            stringResource(R.string.delayed_send_bar_sending)
        } else {
            pluralStringResource(R.plurals.delayed_send_bar_label, secondsLeft, secondsLeft)
        }
    Column(modifier = modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        LinearProgressIndicator(
            progress = { progress },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .semantics {
                        contentDescription = label
                        stateDescription = label
                    },
        )
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            val nowDescription = stringResource(R.string.delayed_send_bar_now_description)
            val cancelDescription = stringResource(R.string.delayed_send_bar_cancel_description)
            TextButton(
                onClick = onCancel,
                modifier = Modifier.semantics { contentDescription = cancelDescription },
            ) { Text(stringResource(R.string.delayed_send_cancel)) }
            TextButton(
                onClick = onSendNow,
                modifier = Modifier.semantics { contentDescription = nowDescription },
            ) { Text(stringResource(R.string.delayed_send_now)) }
        }
    }
}
