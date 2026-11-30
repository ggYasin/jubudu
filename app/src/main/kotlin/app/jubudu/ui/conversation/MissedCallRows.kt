package app.jubudu.ui.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.ui.components.DialableNumber

/** Missed-call rows between messages of the caller's conversation (F12): "Missed call (2) at 17:06", Call and Message. */
@Composable
internal fun MissedCallRows(
    rows: List<CallRow>,
    onCall: (() -> Unit)?,
    onMessage: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        rows.forEach { row ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clickable(onClick = onMessage),
            ) {
                Row(
                    Modifier.padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Outlined.Call, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Text(
                        text =
                            if (row.count > 1) {
                                stringResource(R.string.missed_call_row_many, row.count, row.timeLabel)
                            } else {
                                stringResource(R.string.missed_call_row_one, row.timeLabel)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (onCall != null) TextButton(onClick = onCall) { Text(stringResource(R.string.conversation_call)) }
                    TextButton(onClick = onMessage) { Text(stringResource(R.string.missed_call_action_message)) }
                }
            }
        }
    }
}

/** The calls of an operator's missed-call notice as compact rows: who (contact name or number), how many, when; Call and Message. */
@Composable
internal fun OperatorCallRows(
    calls: List<OperatorCall>,
    onCall: (String) -> Unit,
    onMessage: (OperatorCall) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        calls.forEach { call ->
            Row(
                Modifier.fillMaxWidth().clickable { onMessage(call) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Outlined.Call, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Column(Modifier.weight(1f)) {
                    Text(call.name ?: call.number, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Text(
                        text =
                            if (call.count > 1) {
                                stringResource(R.string.missed_call_row_many, call.count, call.timeLabel)
                            } else {
                                stringResource(R.string.missed_call_row_one, call.timeLabel)
                            },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (DialableNumber.of(call.number) != null) {
                    TextButton(onClick = { onCall(call.number) }) { Text(stringResource(R.string.conversation_call)) }
                }
                TextButton(onClick = { onMessage(call) }) { Text(stringResource(R.string.missed_call_action_message)) }
            }
        }
    }
}
