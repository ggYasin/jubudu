package app.jubudu.ui.restore

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.data.backup.restore.RestoreMode
import app.jubudu.data.backup.restore.RestoreReport
import app.jubudu.ui.common.LocalCalendarStyle
import app.jubudu.ui.common.rememberDisplayLocale
import app.jubudu.ui.common.rememberIs24Hour
import app.jubudu.ui.conversation.MessageMetadata

/**
 * Settings -> Backup & restore -> Restore from backup. Pick a file (XML or the old JSON, told apart by
 * content) or one of the backups found in the chosen backup folder; a dry run shows the counts; the user
 * confirms; progress with Cancel; a result with a problems list that can be copied.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestoreScreen(
    onBack: () -> Unit,
    viewModel: RestoreViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var extrasUri by remember { mutableStateOf<Uri?>(null) }
    val extrasLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) extrasUri = uri }
    val fileLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.pickFile(uri, extrasUri)
        }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.restore_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val phase = state.phase) {
                RestorePhase.Start -> {
                    StartPart(
                        state = state,
                        extrasChosen = extrasUri != null,
                        onPickFile = { fileLauncher.launch(arrayOf("*/*")) },
                        onPickExtras = { extrasLauncher.launch(arrayOf("*/*")) },
                        onPickFound = viewModel::pickFromFolder,
                    )
                }

                is RestorePhase.Analyzing -> {
                    Text(stringResource(R.string.restore_analyzing, phase.label))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.restore_cancel)) }
                }

                is RestorePhase.Preview -> {
                    Text(stringResource(R.string.restore_preview_title), style = MaterialTheme.typography.titleMedium)
                    Text(phase.label, style = MaterialTheme.typography.bodySmall)
                    ModeNote(phase.report.mode)
                    Counts(phase.report, preview = true)
                    if (!phase.hasExtras) Text(stringResource(R.string.restore_no_extras), style = MaterialTheme.typography.bodySmall)
                    Problems(phase.report)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = viewModel::reset) { Text(stringResource(R.string.restore_cancel)) }
                        Button(
                            onClick = viewModel::confirm,
                            enabled =
                                phase.report.toAdd + phase.report.scheduledRestored + phase.report.scheduledAsDraft > 0,
                        ) {
                            Text(stringResource(R.string.restore_confirm))
                        }
                    }
                }

                is RestorePhase.ConfirmOldFormat -> {
                    Text(stringResource(R.string.restore_old_title), style = MaterialTheme.typography.titleMedium)
                    Text(phase.label, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.restore_old_text))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = viewModel::reset) { Text(stringResource(R.string.restore_cancel)) }
                        Button(onClick = viewModel::confirm) { Text(stringResource(R.string.restore_old_confirm)) }
                    }
                }

                is RestorePhase.Running -> {
                    Text(
                        if (phase.total > 0) {
                            stringResource(R.string.restore_running, phase.done, phase.total)
                        } else {
                            stringResource(R.string.restore_running_unknown, phase.done)
                        },
                    )
                    if (phase.total > 0) {
                        LinearProgressIndicator(
                            progress = { (phase.done.toFloat() / phase.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(stringResource(R.string.restore_keep_open), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.restore_cancel)) }
                }

                is RestorePhase.Done -> {
                    DonePart(phase.report, onAgain = viewModel::reset, onClose = onBack)
                }

                is RestorePhase.DoneOldFormat -> {
                    val r = phase.result
                    Text(stringResource(R.string.restore_done_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.restore_done_old, r.messages, r.transactions, r.accounts, r.rules, r.reminders))
                    Button(onClick = onBack) { Text(stringResource(R.string.restore_done_close)) }
                }

                is RestorePhase.Failed -> {
                    Text(
                        phase.reason?.let { stringResource(R.string.restore_failed_reason, it) } ?: stringResource(R.string.restore_failed),
                    )
                    Button(onClick = viewModel::reset) { Text(stringResource(R.string.restore_again)) }
                }
            }
        }
    }
}

@Composable
private fun StartPart(
    state: RestoreScreenState,
    extrasChosen: Boolean,
    onPickFile: () -> Unit,
    onPickExtras: () -> Unit,
    onPickFound: (FoundBackup) -> Unit,
) {
    Text(stringResource(R.string.restore_intro), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.restore_found_title), style = MaterialTheme.typography.titleMedium)
    when {
        !state.hasFolder -> {
            Text(stringResource(R.string.restore_no_folder), style = MaterialTheme.typography.bodySmall)
        }

        state.backups.isEmpty() && !state.listing -> {
            Text(
                stringResource(R.string.restore_found_none),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        else -> {
            state.backups.forEach { FoundRow(it, onPickFound) }
        }
    }
    Button(onClick = onPickFile) { Text(stringResource(R.string.restore_pick_file)) }
    Text(stringResource(R.string.restore_pick_extras_hint), style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = onPickExtras) {
        Text(
            if (extrasChosen) stringResource(R.string.restore_pick_extras) + " ✓" else stringResource(R.string.restore_pick_extras),
        )
    }
}

@Composable
private fun FoundRow(
    found: FoundBackup,
    onPick: (FoundBackup) -> Unit,
) {
    val context = LocalContext.current
    val locale = rememberDisplayLocale()
    val calendar = LocalCalendarStyle.current
    val is24Hour = rememberIs24Hour()
    val date =
        found.dateMs?.let {
            MessageMetadata.preciseTimestampLabel(it, is24Hour, locale = locale, calendar = calendar)
        } ?: found.fileName
    val details =
        buildList {
            found.count?.let { add(stringResource(R.string.restore_found_messages, it)) }
            add(
                android.text.format.Formatter
                    .formatShortFileSize(context, found.sizeBytes.coerceAtLeast(0L)),
            )
            if (found.format == BackupFormat.JSON) add(stringResource(R.string.restore_found_old_format))
            if (found.hasExtras) add(stringResource(R.string.restore_found_with_extras))
        }.joinToString(" · ")
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable { onPick(found) }
                .padding(vertical = 8.dp),
    ) {
        Text(date, style = MaterialTheme.typography.bodyLarge)
        Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ModeNote(mode: RestoreMode) {
    Text(
        stringResource(if (mode == RestoreMode.PHONE_STORE_AND_APP) R.string.restore_mode_default else R.string.restore_mode_app_only),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Counts(
    r: RestoreReport,
    preview: Boolean,
) {
    Text(stringResource(R.string.restore_count_in_file, r.inFile))
    Text(stringResource(R.string.restore_count_present, r.alreadyPresent))
    Text(stringResource(R.string.restore_count_to_add, if (preview) r.toAdd else r.added))
    if (r.skippedDrafts > 0) Text(stringResource(R.string.restore_count_drafts, r.skippedDrafts))
    if (r.withProblems > 0) Text(stringResource(R.string.restore_count_problems, r.withProblems))
    if (r.scheduledRestored + r.scheduledAsDraft > 0) {
        Text(stringResource(R.string.restore_count_scheduled, r.scheduledRestored + r.scheduledAsDraft, r.scheduledAsDraft))
    }
}

@Composable
private fun DonePart(
    r: RestoreReport,
    onAgain: () -> Unit,
    onClose: () -> Unit,
) {
    Text(
        stringResource(if (r.cancelled) R.string.restore_done_cancelled else R.string.restore_done_title),
        style = MaterialTheme.typography.titleMedium,
    )
    ModeNote(r.mode)
    Text(stringResource(R.string.restore_count_in_file, r.inFile))
    Text(stringResource(R.string.restore_count_present, r.alreadyPresent))
    Text(stringResource(R.string.restore_done_added, r.added, r.smsAdded, r.mmsAdded))
    if (r.mode == RestoreMode.PHONE_STORE_AND_APP) Text(stringResource(R.string.restore_done_phone_store, r.writtenToPhoneStore))
    if (r.extrasApplied > 0) Text(stringResource(R.string.restore_done_extras, r.extrasApplied))
    if (r.keptOutByBlockList > 0) Text(stringResource(R.string.restore_done_block_list, r.keptOutByBlockList))
    if (r.skippedDrafts > 0) Text(stringResource(R.string.restore_count_drafts, r.skippedDrafts))
    if (r.withProblems > 0) Text(stringResource(R.string.restore_count_problems, r.withProblems))
    if (r.scheduledRestored + r.scheduledAsDraft > 0) {
        Text(stringResource(R.string.restore_count_scheduled, r.scheduledRestored + r.scheduledAsDraft, r.scheduledAsDraft))
    }
    if (r.dataInFile > 0) {
        Text(stringResource(R.string.restore_done_data, r.dataAccounts, r.dataTransactions, r.dataReminders, r.dataPins))
    }
    Problems(r)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onAgain) { Text(stringResource(R.string.restore_again)) }
        Button(onClick = onClose) { Text(stringResource(R.string.restore_done_close)) }
    }
}

@Composable
private fun Problems(r: RestoreReport) {
    if (r.problems.isEmpty()) return
    val clipboard = LocalClipboardManager.current
    Text(stringResource(R.string.restore_problems_title), style = MaterialTheme.typography.titleSmall)
    r.problems.take(MAX_SHOWN).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(r.problems.joinToString("\n"))) }) {
        Text(stringResource(R.string.restore_problems_copy))
    }
}

private const val MAX_SHOWN = 30
