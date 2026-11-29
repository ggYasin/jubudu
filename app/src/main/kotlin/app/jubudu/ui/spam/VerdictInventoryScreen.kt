package app.jubudu.ui.spam

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.ShareIntents
import app.jubudu.domain.rules.VerdictEntry
import app.jubudu.domain.rules.VerdictKind
import app.jubudu.ui.common.RelativeTime
import app.jubudu.ui.common.rememberRelativeTimeStrings
import app.jubudu.ui.components.SwipeDismissSnackbarHost
import app.jubudu.ui.components.TooltipIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The two inventories behind the manual "Spam" / "Not spam" choices (F11, F23): rows with
 * date, sender, body (and the matching rule for F23); select, copy, export, share, and clear
 * a choice. Membership follows the CURRENT rules.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerdictInventoryScreen(
    onBack: () -> Unit,
    viewModel: VerdictInventoryViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val strings = rememberRelativeTimeStrings()
    val dateLabel: (Long) -> String = { RelativeTime.dateLabel(it, strings) }
    val copiedText = stringResource(R.string.verdict_copied)
    val shareTitle = stringResource(R.string.verdict_share)
    val exportedText = stringResource(R.string.verdict_exported)
    val exportFailedText = stringResource(R.string.verdict_export_failed)
    val pendingOutput by viewModel.pendingOutput.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }

    // The last "Mask digits" choice is remembered (a per-viewer convenience, not a setting).
    LaunchedEffect(Unit) { viewModel.setMaskDigits(MaskMemory.read(context)) }

    fun writeExport(uri: android.net.Uri?) {
        val payload = viewModel.pendingExport.value
        viewModel.pendingExport.value = null
        if (uri == null || payload == null) return
        scope.launch {
            val ok =
                withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray()) } ?: error("no stream")
                    }.isSuccess
                }
            snackbar.showSnackbar(if (ok) exportedText else exportFailedText)
        }
    }
    val launcherText =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { writeExport(it) }
    val launcherJson =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { writeExport(it) }

    pendingOutput?.let { output ->
        AlertDialog(
            onDismissRequest = viewModel::cancelOutput,
            title = { Text(stringResource(R.string.verdict_confirm_title)) },
            text = {
                Column {
                    Text(pluralStringResource(R.plurals.verdict_confirm_body, state.target.size, state.target.size))
                    OptionRow(
                        stringResource(R.string.verdict_option_mask),
                        state.options.maskDigits,
                    ) {
                        viewModel.setMaskDigits(it)
                        MaskMemory.write(context, it)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val chosen = viewModel.confirmOutput() ?: return@TextButton
                        when (chosen) {
                            VerdictOutput.COPY -> {
                                copySensitive(context, viewModel.exportText(state, VerdictExportFormat.TEXT, dateLabel))
                                scope.launch { snackbar.showSnackbar(copiedText) }
                            }

                            VerdictOutput.SHARE -> {
                                context.startActivity(
                                    ShareIntents.chooser(viewModel.exportText(state, VerdictExportFormat.TEXT, dateLabel), shareTitle),
                                )
                            }

                            VerdictOutput.EXPORT_TEXT -> {
                                viewModel.pendingExport.value = viewModel.exportText(state, VerdictExportFormat.TEXT, dateLabel)
                                launcherText.launch("jubudu-spam-choices.txt")
                            }

                            VerdictOutput.EXPORT_JSON -> {
                                viewModel.pendingExport.value = viewModel.exportText(state, VerdictExportFormat.JSON, dateLabel)
                                launcherJson.launch("jubudu-spam-choices.json")
                            }
                        }
                    },
                ) { Text(stringResource(R.string.verdict_confirm_go)) }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelOutput) { Text(stringResource(R.string.verdict_cancel)) } },
        )
    }

    Scaffold(
        snackbarHost = { SwipeDismissSnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.verdict_inventory_title)) },
                navigationIcon = {
                    TooltipIconButton(
                        label = stringResource(R.string.action_back),
                        onClick = onBack,
                        icon = Icons.AutoMirrored.Outlined.ArrowBack,
                    )
                },
                actions = {
                    TooltipIconButton(
                        label = stringResource(R.string.verdict_select_all),
                        onClick = viewModel::selectAll,
                        icon = Icons.Outlined.SelectAll,
                    )
                    TooltipIconButton(
                        label = stringResource(R.string.verdict_clear_choice),
                        onClick = { viewModel.clearChoice(state.selected) },
                        icon = Icons.Outlined.Clear,
                        enabled = state.selected.isNotEmpty(),
                    )
                    TooltipIconButton(
                        label = stringResource(R.string.verdict_more),
                        onClick = { menuOpen = true },
                        icon = Icons.Outlined.MoreVert,
                    )
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        listOf(
                            R.string.verdict_copy to VerdictOutput.COPY,
                            R.string.verdict_share to VerdictOutput.SHARE,
                            R.string.verdict_export_text to VerdictOutput.EXPORT_TEXT,
                            R.string.verdict_export_json to VerdictOutput.EXPORT_JSON,
                        ).forEach { (label, output) ->
                            DropdownMenuItem(
                                text = { Text(stringResource(label)) },
                                onClick = {
                                    menuOpen = false
                                    viewModel.requestOutput(output)
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val kinds = VerdictKind.entries
            TabRow(selectedTabIndex = kinds.indexOf(state.tab)) {
                kinds.forEach { kind ->
                    Tab(
                        selected = state.tab == kind,
                        onClick = { viewModel.selectTab(kind) },
                        text = {
                            Text(
                                stringResource(
                                    if (kind == VerdictKind.MARKED_SPAM_NO_RULE) {
                                        R.string.verdict_tab_marked_spam
                                    } else {
                                        R.string.verdict_tab_marked_not_spam
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            OptionRow(stringResource(R.string.verdict_option_rules), state.options.includeRules, viewModel::setIncludeRules)
            OptionRow(stringResource(R.string.verdict_option_mask), state.options.maskDigits, viewModel::setMaskDigits)
            if (state.entries.isEmpty()) {
                Text(
                    stringResource(
                        if (state.tab == VerdictKind.MARKED_SPAM_NO_RULE) R.string.verdict_empty_spam else R.string.verdict_empty_not_spam,
                    ),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(state.entries, key = { it.message.id }) { entry ->
                    EntryRow(entry, entry.message.id in state.selected, dateLabel) { viewModel.toggle(entry.message.id) }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun EntryRow(
    entry: VerdictEntry,
    selected: Boolean,
    dateLabel: (Long) -> String,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(
                "${dateLabel(entry.message.timestamp)} - ${entry.message.sender}",
                style = MaterialTheme.typography.labelMedium,
            )
            entry.rule?.let {
                Text(
                    stringResource(R.string.verdict_matched_rule, it.name ?: it.id, it.id),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(entry.message.body, style = MaterialTheme.typography.bodyMedium, maxLines = 6)
        }
    }
}

/** Copies [text] to the clipboard flagged sensitive (API 33+), so keyboards and previews hide it. */
private fun copySensitive(
    context: android.content.Context,
    text: String,
) {
    val clip = android.content.ClipData.newPlainText("", text)
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        clip.description.extras =
            android.os.PersistableBundle().apply {
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
    }
    (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
}

/** The last "Mask digits" choice of the export confirmation; storage trouble just means the default (off). */
private object MaskMemory {
    private const val FILE = "verdict_export"
    private const val KEY = "mask_digits"

    fun read(context: android.content.Context): Boolean =
        runCatching { context.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE).getBoolean(KEY, false) }
            .getOrDefault(false)

    fun write(
        context: android.content.Context,
        value: Boolean,
    ) {
        runCatching {
            context
                .getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY, value)
                .apply()
        }
    }
}
