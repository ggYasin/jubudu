package app.jubudu.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.ui.components.DeleteConfirmationDialog
import app.jubudu.ui.components.SwipeDismissSnackbarHost
import app.jubudu.ui.components.TooltipIconButton
import kotlinx.coroutines.launch

internal enum class SettingsDialog {
    THEME,
    INBOX_PILL_ORDER,
    INBOX_VISIBLE_PILLS,
    FINANCE_PILL_ORDER,
    FINANCE_VISIBLE_PILLS,
    ALERTS_PILL_ORDER,
    ALERTS_VISIBLE_PILLS,
    LOGO_BACKGROUND,
    MESSAGE_TEXT_SIZE,
    TIME_FORMAT,
    CALENDAR_SYSTEM,
    SHAMSI_MONTH_NAMES,
    SHAMSI_DIGITS,
    NOTIFICATION_ACTIONS,
    SWIPE_START,
    SWIPE_END,
    SWIPE_DEAD_ZONE,
    DEFAULT_SCREEN,
    DEFAULT_FILTER,
    DEFAULT_FINANCE_FILTER,
    FINANCE_CURRENCY,
    OTP_DELETE,
    DELAYED_SEND_DELAY,
    BIN_RETENTION,
    MESSAGE_SORT_ORDER,
    SELECTION_ACTION_ORDER,
    OTP_SIZE,
    CODE_ARRIVAL,
    CLEAR_OTP,
    SIGNATURE,
    BLOCK_LIST,
    MUTED_SENDERS,
    BACKUP_FREQUENCY,
    BACKUP_KEEP,
    SORT_CONFIRM,
    KEEP_PROVIDER_OFF_CONFIRM,
}

/**
 * One settings row in the declarative list the screens render and the
 * search filters. [title] and [summary] carry the resolved user-visible
 * strings so the search matches exactly what is on screen; [content] renders
 * the row itself (a plain row, a toggle, an action, or the inline sort
 * progress) with its behaviour unchanged. [item] is the catalog entry the
 * row renders - the handle a highlight targets - and is null only for the
 * top-level screen's "open this sub-screen" entries.
 *
 * [content] receives the decorative leading icon the SURFACE wants shown
 * (see [SettingsRowList]): the top-level screen passes the section's
 * catalog icon, a sub-screen and the search results pass null. The same
 * row therefore renders with or without its icon through one code path.
 */
internal class SettingsRowEntry(
    val section: SettingsSection,
    val title: String,
    val summary: String,
    val item: SettingsItem? = null,
    val content: @Composable (leadingIcon: ImageVector?) -> Unit,
)

/**
 * Where the settings rows navigate to. One bundle rather than six lambdas
 * on each of the two settings screens, so the shell wires the targets once.
 */
class SettingsNavigation(
    val onManageRules: () -> Unit,
    val onArchived: () -> Unit,
    val onRecycleBin: () -> Unit,
    val onPermissions: () -> Unit,
    val onPrivacyPolicy: () -> Unit,
    val onLicenses: () -> Unit,
    val onShareLogs: () -> Unit,
)

/**
 * Settings root: one entry per section (see [settingsTopLevelEntries]) - a
 * sub-screen opener listing the rows it holds, or the section's single row
 * rendered in place - searchable from the top bar across EVERY row,
 * including those inside sub-screens. A nested search hit navigates to its
 * sub-screen with the row highlighted, via [onOpenSection].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    /**
     * Row to flash on arrival. A row that lives on a sub-screen flashes its
     * section's entry here (the sub-screen itself is what a deep link
     * pushes on top - see Routes.settingsPath), so an old link that only
     * reaches this screen still points the way.
     */
    highlight: SettingsItem? = null,
    onBack: () -> Unit,
    /** Open [SettingsSection]'s sub-screen, optionally scrolled to and flashing one of its rows. */
    onOpenSection: (SettingsSection, SettingsItem?) -> Unit,
    navigation: SettingsNavigation,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searchActive) {
        if (searchActive) searchFocus.requestFocus()
    }

    SettingsRowsHost(viewModel = viewModel, navigation = navigation) { rows, busy, snackbarHostState ->
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        if (searchActive) {
                            TextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text(stringResource(R.string.settings_search_hint)) },
                                singleLine = true,
                                colors =
                                    TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                    ),
                                modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                            )
                        } else {
                            Text(stringResource(R.string.settings_title))
                        }
                    },
                    navigationIcon = {
                        TooltipIconButton(
                            label =
                                if (searchActive) {
                                    stringResource(R.string.settings_search_close)
                                } else {
                                    stringResource(R.string.action_back)
                                },
                            onClick = {
                                if (searchActive) {
                                    searchActive = false
                                    query = ""
                                } else {
                                    onBack()
                                }
                            },
                            icon = Icons.AutoMirrored.Outlined.ArrowBack,
                        )
                    },
                    actions = {
                        if (searchActive) {
                            if (query.isNotEmpty()) {
                                TooltipIconButton(
                                    label = stringResource(R.string.settings_search_clear),
                                    onClick = { query = "" },
                                    icon = Icons.Outlined.Close,
                                )
                            }
                        } else {
                            TooltipIconButton(
                                label = stringResource(R.string.settings_search),
                                onClick = { searchActive = true },
                                icon = Icons.Outlined.Search,
                            )
                        }
                    },
                )
            },
            snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        ) { padding ->
            val effectiveQuery = if (searchActive) query else ""
            if (effectiveQuery.isBlank()) {
                // The section list. A sub-screen entry's summary names the rows
                // it holds, so what lives behind it is visible without a tap.
                // Every entry leads with its section's catalog icon (see
                // SettingsSection.icon) - a direct row reuses the very control
                // the search renders, only decorated here.
                val entries =
                    settingsTopLevelEntries().map { entry ->
                        when (entry) {
                            is SettingsTopLevelEntry.Direct -> {
                                rows.first { it.item == entry.item }
                            }

                            is SettingsTopLevelEntry.SubScreen -> {
                                val sectionTitle = stringResource(entry.section.titleRes)
                                val heldRows = rows.filter { it.section == entry.section }.joinToString { it.title }
                                SettingsRowEntry(entry.section, sectionTitle, heldRows) { leadingIcon ->
                                    SettingRow(
                                        title = sectionTitle,
                                        subtitle = heldRows,
                                        singleLineSubtitle = true,
                                        onClick = { onOpenSection(entry.section, null) },
                                        leadingIcon = leadingIcon,
                                    )
                                }
                            }
                        }
                    }
                SettingsRowList(
                    rows = entries,
                    busy = busy,
                    showHeaders = false,
                    leadingIcon = { it.section.icon },
                    // A nested target flashes its section's entry: the row
                    // itself is on the sub-screen a deep link pushes next.
                    isHighlightTarget = { row ->
                        highlight != null && (row.item == highlight || (row.item == null && row.section == highlight.section))
                    },
                    highlightKey = highlight,
                    modifier = Modifier.fillMaxSize().padding(padding),
                )
            } else {
                // Search spans every row on every screen. A hit keeps its
                // section header for context; a nested hit renders as a
                // navigation row that opens its sub-screen with the row
                // flashed, a top-level hit renders its real control in place.
                // No leading icons here: the header already names the
                // section, and icons on only the few top-level hits among
                // plain nested ones would read as an inconsistency.
                val matches = searchSettingsRows(rows, effectiveQuery)
                if (matches.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_search_empty, query),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(padding).padding(24.dp),
                    )
                } else {
                    val results =
                        matches.map { row ->
                            val item = row.item
                            if (item != null && item.nested) {
                                SettingsRowEntry(row.section, row.title, row.summary, item) {
                                    SettingRow(
                                        title = row.title,
                                        subtitle = row.summary,
                                        onClick = { onOpenSection(item.section, item) },
                                    )
                                }
                            } else {
                                row
                            }
                        }
                    SettingsRowList(
                        rows = results,
                        busy = busy,
                        showHeaders = true,
                        leadingIcon = { null },
                        isHighlightTarget = { false },
                        highlightKey = null,
                        modifier = Modifier.fillMaxSize().padding(padding),
                    )
                }
            }
        }
    }
}

/**
 * One section's rows on their own screen. The title bar names the section,
 * so no header is drawn; a [highlight] arriving from search or a deep link
 * scrolls to that row and flashes it exactly as the root screen used to.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSectionScreen(
    section: SettingsSection,
    highlight: SettingsItem? = null,
    onBack: () -> Unit,
    navigation: SettingsNavigation,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    SettingsRowsHost(viewModel = viewModel, navigation = navigation) { rows, busy, snackbarHostState ->
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(section.titleRes)) },
                    navigationIcon = {
                        TooltipIconButton(
                            label = stringResource(R.string.action_back),
                            onClick = onBack,
                            icon = Icons.AutoMirrored.Outlined.ArrowBack,
                        )
                    },
                )
            },
            snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        ) { padding ->
            SettingsRowList(
                rows = rows.filter { it.section == section },
                busy = busy,
                showHeaders = false,
                // Sub-screen rows stay plain: only the root screen carries icons.
                leadingIcon = { null },
                isHighlightTarget = { row -> highlight != null && row.item == highlight },
                highlightKey = highlight,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    }
}

/**
 * Search over the row catalog: a keyword may match the row's title, its
 * summary, or the name of the section it lives in, so "about" lists every
 * About row and a nested hit is found by what its section is called too.
 */
@Composable
internal fun searchSettingsRows(
    rows: List<SettingsRowEntry>,
    query: String,
): List<SettingsRowEntry> {
    val sectionTitles = SettingsSection.entries.associateWith { stringResource(it.titleRes) }
    return filterSettingsRows(rows, query, { it.title }) { "${sectionTitles.getValue(it.section)} ${it.summary}" }
}

/**
 * Everything both settings screens share below the top bar: the ViewModel
 * state, the file pickers, the snackbar events, the dialogs, and the full
 * row catalog resolved to entries. [content] gets every visible row (the
 * root shows the sections and searches all of them; a sub-screen filters
 * to its own), whether a long-running job is busy, and the snackbar host
 * state for its scaffold.
 */
@Composable
private fun SettingsRowsHost(
    viewModel: SettingsViewModel,
    navigation: SettingsNavigation,
    content: @Composable (rows: List<SettingsRowEntry>, busy: Boolean, snackbarHostState: SnackbarHostState) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingOtpClear by viewModel.pendingOtpClear.collectAsStateWithLifecycle()
    val pendingBinRetention by viewModel.pendingBinRetention.collectAsStateWithLifecycle()
    val senderSuggestions by viewModel.senderSuggestions.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val dialogState = remember { mutableStateOf<SettingsDialog?>(null) }

    val restoreFailed = stringResource(R.string.settings_restore_failed)
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()

    // Source code / Support rows (Star on GitHub): hand the URL to
    // whatever app claims it; a missing handler (no browser)
    // surfaces a snackbar, never a crash.
    val linkNoHandler = stringResource(R.string.settings_link_no_handler)
    val openLink: (String) -> Unit = { url ->
        if (!ExternalLinks.open(context, url)) {
            scope.launch { snackbarHostState.showSnackbar(linkNoHandler) }
        }
    }

    // Customise notifications: hands off to Android's own notification
    // settings for this app (channel list on 26+, app details page before
    // channels existed). A ROM with neither screen gets a snackbar - a row
    // that silently does nothing is worse than no row.
    val systemSettingsUnavailable = stringResource(R.string.settings_system_notifications_no_handler)
    val openSystemNotificationSettings: () -> Unit = {
        if (!ExternalLinks.openAppNotificationSettings(context)) {
            scope.launch { snackbarHostState.showSnackbar(systemSettingsUnavailable) }
        }
    }

    val restoreLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.restoreFrom(uri)
        }
    val settingsBackupLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) viewModel.backupSettingsTo(uri)
        }
    val settingsRestoreLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.restoreSettingsFrom(uri)
        }
    // Automatic-backup directory: the grant must outlive this Activity, so
    // the persistable permission is taken here, before the ViewModel ever
    // stores the uri - a stored uri is always a usable one.
    val backupDirectoryLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            viewModel.onBackupDirectoryPicked(uri?.toString())
        }
    // Direct call: CALL_PHONE is requested HERE, when the user switches the
    // toggle on - never at first launch. Whatever the dialog's answer, the
    // user's intent was ON, so ON is what goes to the ViewModel: it re-reads
    // the grant from the package manager - the ONE source of truth for
    // whether the permission is held - stores the preference only if it is,
    // and on a denial leaves the toggle off AND explains why
    // (DirectCallDenied). Passing the raw result through would turn a
    // denial into a silent "off" that never reaches the explanation.
    // Switching off needs no permission.
    val callPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            viewModel.setDirectCall(true)
        }
    val setDirectCall: (Boolean) -> Unit = { on ->
        when {
            !on -> viewModel.setDirectCall(false)
            DirectCall.isPermitted(context) -> viewModel.setDirectCall(true)
            else -> callPermissionLauncher.launch(DirectCall.PERMISSION)
        }
    }
    // First-time DAILY/WEEKLY selection with no directory yet: the ViewModel
    // parks the requested frequency and this launches the picker for it.
    val pendingBackupFrequency by viewModel.pendingBackupFrequency.collectAsStateWithLifecycle()
    LaunchedEffect(pendingBackupFrequency) {
        if (pendingBackupFrequency != null) backupDirectoryLauncher.launch(null)
    }
    // "Back up now" with no folder yet: same picker, the backup starts after the grant.
    val pendingBackupNow by viewModel.pendingBackupNow.collectAsStateWithLifecycle()
    LaunchedEffect(pendingBackupNow) {
        if (pendingBackupNow) backupDirectoryLauncher.launch(null)
    }

    LaunchedEffect(Unit) {
        viewModel.eventFlow.collect { event ->
            snackbarHostState.showSnackbar(
                when (event) {
                    SettingsEvent.BackupStarted -> {
                        resources.getString(R.string.backup_started)
                    }

                    SettingsEvent.BackupDirectoryDeclined -> {
                        resources.getString(R.string.settings_backup_dir_declined)
                    }

                    is SettingsEvent.RestoreDone -> {
                        val r = event.result
                        buildString {
                            append(
                                resources.getString(
                                    R.string.settings_restore_done_counts,
                                    r.messages,
                                    r.transactions,
                                    r.accounts,
                                    r.rules,
                                    r.reminders,
                                ),
                            )
                            if (r.defaultedValues > 0 || r.skippedRows > 0) {
                                append(' ')
                                append(
                                    resources.getString(
                                        R.string.settings_restore_done_issues,
                                        r.defaultedValues,
                                        r.skippedRows,
                                    ),
                                )
                            }
                        }
                    }

                    is SettingsEvent.RestoreFailed -> {
                        event.reason
                            ?.let { resources.getString(R.string.settings_restore_failed_reason, it) }
                            ?: restoreFailed
                    }

                    SettingsEvent.SettingsBackupDone -> {
                        resources.getString(R.string.settings_backup_settings_done)
                    }

                    SettingsEvent.SettingsBackupFailed -> {
                        resources.getString(R.string.settings_backup_settings_failed)
                    }

                    is SettingsEvent.SettingsRestoreDone -> {
                        buildString {
                            append(
                                resources.getString(
                                    R.string.settings_restore_settings_done,
                                    event.result.applied,
                                ),
                            )
                            if (event.result.rules > 0) {
                                append(' ')
                                append(
                                    resources.getString(
                                        R.string.settings_restore_settings_rules,
                                        event.result.rules,
                                    ),
                                )
                            }
                            if (event.result.verdictsInFile > 0) {
                                append(' ')
                                append(
                                    resources.getString(
                                        R.string.verdict_restore_result,
                                        event.result.verdicts,
                                        event.result.verdictsInFile,
                                    ),
                                )
                            }
                            if (event.result.skipped > 0) {
                                append(' ')
                                append(
                                    resources.getString(
                                        R.string.settings_restore_settings_skipped,
                                        event.result.skipped,
                                    ),
                                )
                            }
                        }
                    }

                    SettingsEvent.SettingsRestoreFailed -> {
                        resources.getString(R.string.settings_restore_settings_failed)
                    }

                    is SettingsEvent.SortDone -> {
                        resources.getString(R.string.settings_sort_done_count, event.count)
                    }

                    is SettingsEvent.OtpCleared -> {
                        resources.getString(R.string.settings_clear_otp_done, event.count)
                    }

                    SettingsEvent.OtpClearEmpty -> {
                        resources.getString(R.string.settings_clear_otp_empty)
                    }

                    SettingsEvent.LastSectionKept -> {
                        resources.getString(R.string.settings_last_section_kept)
                    }

                    SettingsEvent.MuteRefusedBlocked -> {
                        resources.getString(R.string.settings_mute_refused_blocked)
                    }

                    SettingsEvent.DirectCallDenied -> {
                        resources.getString(R.string.settings_direct_call_denied)
                    }

                    SettingsEvent.DirectCallRevoked -> {
                        resources.getString(R.string.settings_direct_call_revoked)
                    }
                },
            )
        }
    }

    val ui =
        SettingsContext(
            state = state,
            viewModel = viewModel,
            senderSuggestions = senderSuggestions,
            dialogState = dialogState,
            onBackupNow = viewModel::backupNow,
            onRestore = { restoreLauncher.launch(arrayOf("application/json", "text/plain")) },
            onBackupSettings = { settingsBackupLauncher.launch(BackupFileNames.manualSettings(System.currentTimeMillis())) },
            onRestoreSettings = { settingsRestoreLauncher.launch(arrayOf("application/json", "text/plain")) },
            onPickBackupLocation = { backupDirectoryLauncher.launch(null) },
            onManageRules = navigation.onManageRules,
            onArchived = navigation.onArchived,
            onRecycleBin = navigation.onRecycleBin,
            onPermissions = navigation.onPermissions,
            onPrivacyPolicy = navigation.onPrivacyPolicy,
            onLicenses = navigation.onLicenses,
            onShareLogs = navigation.onShareLogs,
            onOpenLink = openLink,
            onSystemNotificationSettings = openSystemNotificationSettings,
            onDirectCall = setDirectCall,
        )
    val rows = ui.settingsRowEntries()

    content(rows, state.busy, snackbarHostState)

    ui.dialog?.let { which ->
        ui.messagesDialogs(which)
        ui.appearanceDialogs(which)
        ui.notificationsDialogs(which)
        ui.otpDialogs(which)
        ui.inboxDialogs(which)
        ui.financeDialogs(which)
        ui.alertsDialogs(which)
        ui.startupDialogs(which)
        ui.backupDialogs(which)
        ui.signatureDialogs(which)
    }

    // Confirm-before-delete for the manual OTP cleanup: reuses the shared
    // delete dialog because this also removes the messages from the system
    // SMS provider and cannot be undone.
    pendingBinRetention?.let { pending ->
        DeleteConfirmationDialog(
            title = stringResource(R.string.settings_bin_retention_confirm_title),
            text =
                stringResource(
                    R.string.settings_bin_retention_confirm_text,
                    pending.count,
                    binRetentionLabel(pending.retention),
                ),
            onConfirm = viewModel::confirmBinRetention,
            onDismiss = viewModel::dismissBinRetention,
        )
    }

    pendingOtpClear?.let { pending ->
        DeleteConfirmationDialog(
            title = stringResource(R.string.settings_clear_otp_confirm_title),
            text =
                stringResource(
                    if (state.recycleBinEnabled) {
                        R.string.settings_clear_otp_confirm_text_bin
                    } else {
                        R.string.settings_clear_otp_confirm_text
                    },
                    pending.count,
                ),
            onConfirm = viewModel::confirmClearOtp,
            onDismiss = viewModel::dismissClearOtp,
        )
    }
}
