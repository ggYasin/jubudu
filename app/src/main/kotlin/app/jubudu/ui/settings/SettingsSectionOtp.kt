package app.jubudu.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jubudu.R
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.domain.model.OtpAutoDeletePolicy
import app.jubudu.domain.model.OtpDisplaySize
import app.jubudu.notification.canDrawOverlays
import app.jubudu.notification.overlayPermissionIntent
import app.jubudu.ui.components.otpPreviewFontSp

/** Rows of the Otp section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.otpRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.OTP_CODE_ARRIVAL -> {
            row(section, title, codeArrivalLabel(state.codeArrivalMode)) { openDialog(SettingsDialog.CODE_ARRIVAL) }
        }

        SettingsItem.OTP_POPUP_PERMISSION -> {
            val context = LocalContext.current
            val granted = canDrawOverlays(context)
            val summary =
                stringResource(
                    if (granted) R.string.settings_code_popup_permission_on else R.string.settings_code_popup_permission_off,
                )
            rowEnabled(section, title, summary, enabled = !granted) {
                runCatching { context.startActivity(overlayPermissionIntent(context)) }
            }
        }

        SettingsItem.OTP_NEVER_FROM_CONTACTS -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_code_never_contacts_summary),
                checked = state.neverCodesFromContacts,
                onToggle = viewModel::setNeverCodesFromContacts,
            )
        }

        SettingsItem.OTP_MARK_READ -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_code_mark_read_summary),
                checked = state.markCodeMessagesRead,
                onToggle = viewModel::setMarkCodeMessagesRead,
            )
        }

        SettingsItem.OTP_AUTO_DELETE -> {
            row(section, title, otpDeleteLabel(state.otpAutoDeletePolicy)) {
                openDialog(SettingsDialog.OTP_DELETE)
            }
        }

        SettingsItem.OTP_SIZE -> {
            row(section, title, otpSizeLabel(state.otpDisplaySize)) { openDialog(SettingsDialog.OTP_SIZE) }
        }

        // One-shot ACTION, not a preference: the leading icon and the
        // "runs now" copy keep it visually distinct from "Auto delete
        // OTP" above, which is the recurring policy.
        SettingsItem.CLEAR_OTP -> {
            val clearOtpSummary = stringResource(R.string.settings_clear_otp_summary)
            SettingsRowEntry(section, title, clearOtpSummary) {
                ActionRow(
                    icon = Icons.Outlined.DeleteSweep,
                    title = title,
                    subtitle = clearOtpSummary,
                    onClick = { openDialog(SettingsDialog.CLEAR_OTP) },
                )
            }
        }

        else -> {
            error("Not a Otp row: $item")
        }
    }

/** Dialogs opened from the Otp section's rows. */
@Composable
internal fun SettingsContext.otpDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.CODE_ARRIVAL -> {
            RadioDialog(
                title = stringResource(R.string.settings_code_arrival),
                options = CodeArrivalMode.entries.map { it to codeArrivalLabel(it) },
                selected = state.codeArrivalMode,
                onSelect = {
                    viewModel.setCodeArrivalMode(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
                note = stringResource(codeArrivalNoteRes(state.codeArrivalMode)),
            )
        }

        SettingsDialog.OTP_DELETE -> {
            RadioDialog(
                title = stringResource(R.string.settings_otp_auto_delete),
                options = OtpAutoDeletePolicy.entries.map { it to otpDeleteLabel(it) },
                selected = state.otpAutoDeletePolicy,
                onSelect = {
                    viewModel.setOtpAutoDeletePolicy(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.OTP_SIZE -> {
            OtpSizeDialog(
                selected = state.otpDisplaySize,
                onSelect = {
                    viewModel.setOtpDisplaySize(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.CLEAR_OTP -> {
            ClearOtpDialog(
                onContinue = { range ->
                    viewModel.requestClearOtp(range)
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

/**
 * Single-choice picker for the one-shot OTP cleanup. Unlike [RadioDialog]
 * nothing is pre-selected and nothing is persisted: the choice only feeds the
 * confirmation step that follows.
 */
@Composable
private fun ClearOtpDialog(
    onContinue: (ClearOtpRange) -> Unit,
    onDismiss: () -> Unit,
) {
    var choice by remember { mutableStateOf<ClearOtpRange?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_clear_otp)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.settings_clear_otp_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ClearOtpRange.entries.forEach { range ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = choice == range,
                                    onClick = { choice = range },
                                    role = Role.RadioButton,
                                ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == range, onClick = null)
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Text(clearOtpRangeLabel(range))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = choice != null,
                onClick = { choice?.let(onContinue) },
            ) { Text(stringResource(R.string.action_continue)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun clearOtpRangeLabel(range: ClearOtpRange): String =
    when (range) {
        ClearOtpRange.ALL -> stringResource(R.string.clear_otp_all)
        ClearOtpRange.OLDER_THAN_1_DAY -> stringResource(R.string.clear_otp_1_day)
        ClearOtpRange.OLDER_THAN_3_DAYS -> stringResource(R.string.clear_otp_3_days)
        ClearOtpRange.OLDER_THAN_1_WEEK -> stringResource(R.string.clear_otp_1_week)
        ClearOtpRange.OLDER_THAN_2_WEEKS -> stringResource(R.string.clear_otp_2_weeks)
        ClearOtpRange.OLDER_THAN_1_MONTH -> stringResource(R.string.clear_otp_1_month)
    }

/**
 * OTP size picker with a live preview of the digit size: exactly five
 * options, Option 1 (smallest) to Option 5 (largest). Option 2 is the
 * default - there is no separate "Default" entry.
 */
@Composable
private fun OtpSizeDialog(
    selected: OtpDisplaySize,
    onSelect: (OtpDisplaySize) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_otp_size)) },
        text = {
            Column {
                OtpDisplaySize.entries.forEach { size ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected == size,
                                    onClick = { onSelect(size) },
                                    role = Role.RadioButton,
                                ).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == size, onClick = null)
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Column {
                            Text(otpSizeLabel(size))
                            Text(
                                text = "123456",
                                fontFamily = FontFamily.Monospace,
                                fontSize = otpPreviewFontSp(size).sp,
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun codeArrivalLabel(mode: CodeArrivalMode): String =
    when (mode) {
        CodeArrivalMode.OFF -> stringResource(R.string.code_arrival_off)
        CodeArrivalMode.COPY_SILENT -> stringResource(R.string.code_arrival_copy_silent)
        CodeArrivalMode.COPY_AND_NOTIFY -> stringResource(R.string.code_arrival_copy_notify)
        CodeArrivalMode.POPUP -> stringResource(R.string.code_arrival_popup)
    }

@Composable
private fun otpDeleteLabel(policy: OtpAutoDeletePolicy): String =
    when (policy) {
        OtpAutoDeletePolicy.NEVER -> stringResource(R.string.otp_delete_never)
        OtpAutoDeletePolicy.HOURS_24 -> stringResource(R.string.otp_delete_24h)
        OtpAutoDeletePolicy.DAYS_3 -> stringResource(R.string.otp_delete_3d)
        OtpAutoDeletePolicy.DAYS_7 -> stringResource(R.string.otp_delete_7d)
        OtpAutoDeletePolicy.MONTH_1 -> stringResource(R.string.otp_delete_1m)
        OtpAutoDeletePolicy.MONTHS_3 -> stringResource(R.string.otp_delete_3m)
    }

@Composable
private fun otpSizeLabel(size: OtpDisplaySize): String =
    when (size) {
        OtpDisplaySize.OPTION_1 -> stringResource(R.string.otp_size_1)
        OtpDisplaySize.OPTION_2 -> stringResource(R.string.otp_size_2)
        OtpDisplaySize.OPTION_3 -> stringResource(R.string.otp_size_3)
        OtpDisplaySize.OPTION_4 -> stringResource(R.string.otp_size_4)
        OtpDisplaySize.OPTION_5 -> stringResource(R.string.otp_size_5)
    }

/** The note under the "When a code arrives" choice, accurate for the selected mode (only the notification modes have a Copy button). */
internal fun codeArrivalNoteRes(mode: CodeArrivalMode): Int =
    when (mode) {
        CodeArrivalMode.OFF -> R.string.code_arrival_note_off
        CodeArrivalMode.COPY_SILENT -> R.string.code_arrival_note_copy_silent
        CodeArrivalMode.COPY_AND_NOTIFY -> R.string.code_arrival_note_copy_notify
        CodeArrivalMode.POPUP -> R.string.code_arrival_note_popup
    }
