package app.jubudu.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.ui.common.BackupFrequency

/** Rows of the Backup section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.backupRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.BACKUP_NOW -> {
            row(section, title, stringResource(R.string.settings_backup_now_summary), onBackupNow)
        }

        SettingsItem.RESTORE -> {
            row(section, title, stringResource(R.string.settings_restore_summary), onRestore)
        }

        SettingsItem.BACKUP_SETTINGS -> {
            row(section, title, stringResource(R.string.settings_backup_settings_summary), onBackupSettings)
        }

        SettingsItem.RESTORE_SETTINGS -> {
            row(section, title, stringResource(R.string.settings_restore_settings_summary), onRestoreSettings)
        }

        SettingsItem.BACKUP_FREQUENCY -> {
            val frequencyLabel = backupFrequencyLabel(state.backupFrequency)
            val directoryName = backupDirectoryDisplayName(state.backupDirectoryUri)
            // The chosen directory rides along in the summary once
            // automatic backups are active, so where the data lands is
            // visible without opening anything.
            val backupFrequencySummary =
                if (state.backupFrequency != BackupFrequency.OFF && directoryName != null) {
                    stringResource(R.string.settings_backup_frequency_summary, frequencyLabel, directoryName)
                } else {
                    frequencyLabel
                }
            val autoBackupNote = stringResource(R.string.settings_auto_backup_note)
            SettingsRowEntry(section, title, backupFrequencySummary) {
                SettingRow(
                    title = title,
                    subtitle = backupFrequencySummary,
                    onClick = { openDialog(SettingsDialog.BACKUP_FREQUENCY) },
                )
                if (state.backupDirectoryError) {
                    Text(
                        text = stringResource(R.string.settings_backup_dir_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = autoBackupNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        SettingsItem.BACKUP_LOCATION -> {
            row(
                section,
                title,
                backupDirectoryDisplayName(state.backupDirectoryUri)
                    ?: stringResource(R.string.settings_backup_location_not_set),
                onPickBackupLocation,
            )
        }

        else -> {
            error("Not a Backup row: $item")
        }
    }

/** Dialogs opened from the Backup section's rows. */
@Composable
internal fun SettingsContext.backupDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.BACKUP_FREQUENCY -> {
            RadioDialog(
                title = stringResource(R.string.settings_backup_frequency),
                options = BackupFrequency.entries.map { it to backupFrequencyLabel(it) },
                selected = state.backupFrequency,
                onSelect = {
                    viewModel.requestBackupFrequency(it)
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
private fun backupFrequencyLabel(frequency: BackupFrequency): String =
    when (frequency) {
        BackupFrequency.OFF -> stringResource(R.string.frequency_off)
        BackupFrequency.DAILY -> stringResource(R.string.frequency_daily)
        BackupFrequency.WEEKLY -> stringResource(R.string.frequency_weekly)
    }
