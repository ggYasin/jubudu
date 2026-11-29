package app.jubudu.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.jubudu.R

/** Rows of the Signature section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.signatureRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.SIGNATURE -> {
            row(
                section,
                title,
                state.signature.ifBlank { stringResource(R.string.settings_signature_disabled) },
            ) { openDialog(SettingsDialog.SIGNATURE) }
        }

        else -> {
            error("Not a Signature row: $item")
        }
    }

/** Dialogs opened from the Signature section's rows. */
@Composable
internal fun SettingsContext.signatureDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.SIGNATURE -> {
            SignatureDialog(
                initial = state.signature,
                onConfirm = {
                    viewModel.setSignature(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        else -> {
            Unit
        }
    }
}

@Composable
private fun SignatureDialog(
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_signature)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.settings_signature_hint)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
