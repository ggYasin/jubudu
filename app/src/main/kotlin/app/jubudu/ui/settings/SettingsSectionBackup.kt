package app.jubudu.ui.settings

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.data.backup.BackupFailure
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.model.BackupKeep
import app.jubudu.ui.common.BackupFrequency
import app.jubudu.ui.common.LastBackupStatus
import app.jubudu.ui.common.rememberIs24Hour
import app.jubudu.ui.conversation.MessageMetadata
import java.util.Locale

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

        SettingsItem.BACKUP_KEEP -> {
            val keepLabel = backupKeepLabel(state.backupKeep)
            row(section, title, stringResource(R.string.settings_backup_keep_summary, keepLabel)) {
                openDialog(SettingsDialog.BACKUP_KEEP)
            }
        }

        SettingsItem.BACKUP_INCLUDE_ATTACHMENTS -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_backup_include_attachments_summary),
                checked = state.backupIncludeAttachments,
                onToggle = viewModel::setBackupIncludeAttachments,
            )
        }

        SettingsItem.BACKUP_INCLUDE_BIN -> {
            val binSummary = stringResource(R.string.settings_backup_include_bin_summary)
            val binNote = stringResource(R.string.settings_backup_include_bin_note)
            toggle(
                section = section,
                title = title,
                summary = "$binSummary $binNote",
                checked = state.backupIncludeBin,
                onToggle = viewModel::setBackupIncludeBin,
            )
        }

        SettingsItem.BACKUP_STATUS -> {
            val statusSummary = backupStatusSummary(state.lastBackupStatus, state.calendarStyle)
            row(section, title, statusSummary) { }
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

        SettingsDialog.BACKUP_KEEP -> {
            RadioDialog(
                title = stringResource(R.string.settings_backup_keep),
                options = BackupKeep.entries.map { it to backupKeepLabel(it) },
                selected = state.backupKeep,
                onSelect = {
                    viewModel.setBackupKeep(it)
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
private fun backupKeepLabel(keep: BackupKeep): String = keep.count?.toString() ?: stringResource(R.string.settings_backup_keep_all)

/** The "Last backup" row: when, how many, how big, verified, what was left out; or the reason and the last good backup. */
@Composable
private fun backupStatusSummary(
    status: LastBackupStatus?,
    calendar: CalendarStyle,
): String {
    if (status == null) return stringResource(R.string.settings_backup_status_none)
    val context = LocalContext.current
    val is24Hour = rememberIs24Hour()
    val locale = Locale.getDefault()
    val whenOf = { ms: Long -> MessageMetadata.timestampLabel(ms, is24Hour, locale = locale, calendar = calendar) }
    val error = status.error
    val parts = ArrayList<String>()
    if (error != null && error != BackupFailure.LEGACY_JSON_FAILED.name) {
        parts += stringResource(R.string.settings_backup_status_failed, whenOf(status.atMs), stringResource(backupFailureText(error)))
        val good = status.lastSuccessAtMs
        parts +=
            if (good != null) {
                stringResource(R.string.settings_backup_status_last_good, whenOf(good), status.lastSuccessMessages)
            } else {
                stringResource(R.string.settings_backup_status_no_good)
            }
        return parts.joinToString(" ")
    }
    parts +=
        stringResource(
            R.string.settings_backup_status_ok,
            whenOf(status.atMs),
            status.messages,
            Formatter.formatShortFileSize(context, status.sizeBytes),
            stringResource(if (status.verified) R.string.settings_backup_yes else R.string.settings_backup_no),
        )
    if (status.missingAttachments > 0) parts += stringResource(R.string.settings_backup_status_missing, status.missingAttachments)
    if (status.skippedScheduled > 0) parts += stringResource(R.string.settings_backup_status_scheduled, status.skippedScheduled)
    if (error != null) {
        parts += stringResource(backupFailureText(error))
    } else if (status.legacyJsonWritten) {
        parts += stringResource(R.string.settings_backup_status_legacy)
    }
    return parts.joinToString(" ")
}

/** The user-facing sentence for a stored [BackupFailure] name; unknown names read as a write failure. */
@StringRes
internal fun backupFailureText(failureName: String): Int =
    when (runCatching { BackupFailure.valueOf(failureName) }.getOrNull()) {
        BackupFailure.FOLDER_UNAVAILABLE -> R.string.backup_failure_folder
        BackupFailure.INCOMPLETE -> R.string.backup_failure_incomplete
        BackupFailure.VERIFY_FAILED -> R.string.backup_failure_verify
        BackupFailure.RENAME_FAILED -> R.string.backup_failure_rename
        BackupFailure.CHANGED_DURING_BACKUP -> R.string.backup_failure_changed
        BackupFailure.INTERRUPTED -> R.string.backup_failure_interrupted
        BackupFailure.LEGACY_JSON_FAILED -> R.string.backup_failure_legacy
        BackupFailure.WRITE_FAILED, null -> R.string.backup_failure_write
    }

@Composable
private fun backupFrequencyLabel(frequency: BackupFrequency): String =
    when (frequency) {
        BackupFrequency.OFF -> stringResource(R.string.frequency_off)
        BackupFrequency.DAILY -> stringResource(R.string.frequency_daily)
        BackupFrequency.WEEKLY -> stringResource(R.string.frequency_weekly)
    }
