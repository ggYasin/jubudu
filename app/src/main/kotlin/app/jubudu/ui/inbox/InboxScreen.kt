package app.jubudu.ui.inbox

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import app.jubudu.R
import app.jubudu.domain.missedcall.MissedCallDisplay
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.InboxPill
import app.jubudu.domain.model.PillIcon
import app.jubudu.domain.model.SwipeAction
import app.jubudu.mms.MmsSnippet
import app.jubudu.sms.DefaultSmsAppHelper
import app.jubudu.ui.common.DeleteConfirmationText
import app.jubudu.ui.common.UndoUiEvent
import app.jubudu.ui.common.VerdictAction
import app.jubudu.ui.components.AvatarDefaults
import app.jubudu.ui.components.CategoryBadge
import app.jubudu.ui.components.DeleteConfirmationDialog
import app.jubudu.ui.components.EmptyState
import app.jubudu.ui.components.LocalViewOptions
import app.jubudu.ui.components.MessageTextDirection
import app.jubudu.ui.components.MutedIndicator
import app.jubudu.ui.components.MutedIndicatorIcon
import app.jubudu.ui.components.OtpBanner
import app.jubudu.ui.components.PagedRowPlaceholder
import app.jubudu.ui.components.PillIconDialog
import app.jubudu.ui.components.PreviewText
import app.jubudu.ui.components.SelectionState
import app.jubudu.ui.components.SenderAvatar
import app.jubudu.ui.components.SwipeDismissSnackbarHost
import app.jubudu.ui.components.SwipeableMessageItem
import app.jubudu.ui.components.TooltipIconButton
import app.jubudu.ui.components.awaitingFirstPage
import app.jubudu.ui.components.categorySwipe
import app.jubudu.ui.components.displayLabel
import app.jubudu.ui.components.highlighted
import app.jubudu.ui.components.labelRes
import app.jubudu.ui.components.revealTab
import app.jubudu.ui.components.rowTimeText
import app.jubudu.ui.components.vector
import app.jubudu.ui.navigation.PinnedUnderTitleBar
import app.jubudu.ui.navigation.ScrollToTopTitle
import app.jubudu.ui.navigation.SearchSettingsActions
import app.jubudu.ui.navigation.TitleCollapse
import app.jubudu.ui.rules.SenderRuleDialog
import app.jubudu.ui.rules.senderRuleSavedMessage
import app.jubudu.ui.settings.PillRenameDialog
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import kotlinx.coroutines.launch

/** Main inbox: OTP banner, category filter chips and latest-per-sender threads. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun InboxScreen(
    onOpenThread: (Long) -> Unit,
    onOpenMessage: (threadId: Long, messageId: Long) -> Unit,
    onCompose: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onCreateRule: (sender: String, body: String) -> Unit,
    onOpenSpamChoices: () -> Unit = {},
    onEditCategories: () -> Unit = {},
    viewModel: InboxViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val items = viewModel.pagedItems.collectAsLazyPagingItems()
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    // F22: with row swipe actions OFF, the list swipes between categories.
    val listModifier =
        Modifier
            .fillMaxSize()
            .categorySwipe(
                enabled = state.swipeBetweenCategories && !state.swipeActionsEnabled && !selection.active,
                onSwipe = viewModel::swipeCategory,
            )
    val allSelectedPinned by viewModel.allSelectedPinned.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // Hoisted so the title's tap-to-top (ScrollToTopTitle) can drive the list.
    val listState = rememberLazyListState()
    // "Fully drawn" for the system's startup metrics (logcat `Fully drawn ... +Nms`, read by scripts/ci/emulator_perf.sh):
    // the first page of conversations is on screen.
    val hostContext = LocalContext.current
    val hasRows = items.itemCount > 0
    LaunchedEffect(hasRows) {
        if (hasRows) (hostContext as? android.app.Activity)?.reportFullyDrawn()
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val otpCopiedMessage = stringResource(R.string.otp_copied)

    val contactsPermission = rememberPermissionState(Manifest.permission.READ_CONTACTS)
    var hadContactsPermission by remember { mutableStateOf(contactsPermission.status.isGranted) }
    LaunchedEffect(contactsPermission.status.isGranted) {
        val granted = contactsPermission.status.isGranted
        if (granted && !hadContactsPermission) viewModel.onContactsPermissionGranted()
        hadContactsPermission = granted
    }

    // Gmail-style transient undo: every delete/archive surfaces a snackbar
    // whose UNDO reverts the staged action (deletes commit to the system
    // provider only after the window closes - see UndoManager).
    val undoLabel = stringResource(R.string.undo_action)
    val resources = LocalContext.current.resources
    LaunchedEffect(Unit) {
        viewModel.undoEventFlow.collect { event ->
            val message =
                when (event) {
                    is UndoUiEvent.Deleted -> {
                        resources.getQuantityString(R.plurals.undo_deleted, event.count, event.count)
                    }

                    is UndoUiEvent.Archived -> {
                        resources.getQuantityString(R.plurals.undo_archived, event.count, event.count)
                    }
                }
            val result =
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) viewModel.undo()
        }
    }

    // Manual Spam / Not spam: say what happened (and what it does not cover) with an Undo.
    LaunchedEffect(Unit) {
        viewModel.verdictEventFlow.collect { event ->
            val base =
                when (event.action) {
                    VerdictAction.SPAM -> {
                        resources.getQuantityString(R.plurals.verdict_applied_spam, event.count, event.count)
                    }

                    VerdictAction.NOT_SPAM -> {
                        resources.getQuantityString(R.plurals.verdict_applied_not_spam, event.count, event.count)
                    }

                    VerdictAction.CLEAR -> {
                        resources.getQuantityString(R.plurals.verdict_cleared, event.count, event.count)
                    }
                }
            val note =
                if (event.action == VerdictAction.CLEAR) {
                    ""
                } else {
                    buildString {
                        if (event.action == VerdictAction.NOT_SPAM) append(" " + resources.getString(R.string.verdict_snack_not_spam_note))
                        if (event.conversationLevel) append(" " + resources.getString(R.string.verdict_snack_conversation_note))
                    }
                }
            val result =
                snackbarHostState.showSnackbar(
                    message = base + note,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) viewModel.undoVerdict(event)
        }
    }

    // A mute must never be silent about itself: the confirmation names what
    // it covers (OTPs included, scam warnings kept) so nobody later wonders
    // why an OTP did not ping - the muted-bell glyph on the row is the
    // standing reminder.
    val mutedMessage = stringResource(R.string.mute_applied)
    val unmutedMessage = stringResource(R.string.mute_removed)
    LaunchedEffect(Unit) {
        viewModel.muteEventFlow.collect { event ->
            snackbarHostState.showSnackbar(
                message = if (event.muted) mutedMessage else unmutedMessage,
                duration = SnackbarDuration.Short,
            )
        }
    }

    // Long-press menu "Mark all as read": the count snackbar, then the dialog below.
    val markAllReadPrompt by viewModel.markAllReadPrompt.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        viewModel.markAllReadEventFlow.collect { result ->
            snackbarHostState.showSnackbar(
                message =
                    if (result.conversations == 0) {
                        resources.getString(R.string.category_menu_nothing_unread)
                    } else {
                        resources.getQuantityString(
                            R.plurals.category_menu_marked_read,
                            result.conversations,
                            result.conversations,
                        )
                    },
                duration = SnackbarDuration.Short,
            )
        }
    }
    val categoryHiddenMessage = stringResource(R.string.category_menu_hidden)
    LaunchedEffect(Unit) {
        viewModel.pillHiddenEventFlow.collect { event ->
            val result =
                snackbarHostState.showSnackbar(
                    message = categoryHiddenMessage,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) viewModel.unhidePill(event.pill)
        }
    }

    // Losing the default-SMS role means new messages silently stop arriving.
    // Re-check on every resume so returning from the system role dialog (or
    // from another SMS app's settings) updates the banner live. Every check
    // also feeds the catch-up scheduler: regaining the role (or a cold-start
    // provider gap) imports the messages that landed while another app was
    // default.
    val context = LocalContext.current
    val defaultSmsBanner = remember { DefaultSmsBannerState() }
    val defaultSmsLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val held = DefaultSmsAppHelper.isDefaultSmsApp(context)
            viewModel.onSmsRoleChecked(held, regained = defaultSmsBanner.onRoleChecked(held))
        }
    LifecycleResumeEffect(Unit) {
        val held = DefaultSmsAppHelper.isDefaultSmsApp(context)
        viewModel.onSmsRoleChecked(held, regained = defaultSmsBanner.onRoleChecked(held))
        onPauseOrDispose { }
    }

    // "Always sort as…" is the one-step sender rule (issue #38): pick a
    // category, done. The full wizard stays one tap away inside the dialog.
    // Reached from the selection overflow; the SAME SenderRuleDialog the
    // conversation screen opens, so there is one rule-creation path.
    var senderRuleTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    senderRuleTarget?.let { (sender, body) ->
        SenderRuleDialog(
            sender = sender,
            onDismiss = { senderRuleTarget = null },
            onSaved = { saved ->
                senderRuleTarget = null
                // Saving re-sorted the sender's existing messages
                // (RuleScopeResolver -> recategorizeSenderCore), so the
                // selected row has just changed category and, under a
                // category pill, left the list: drop the selection now
                // rather than leave it pointing at a row that moved. A
                // Cancel keeps the selection - nothing moved.
                viewModel.exitSelection()
                scope.launch { snackbarHostState.showSnackbar(senderRuleSavedMessage(resources, saved)) }
            },
            onDetailedRule = {
                senderRuleTarget = null
                viewModel.exitSelection()
                onCreateRule(sender, body)
            },
        )
    }

    // System back exits selection mode instead of leaving the screen.
    BackHandler(enabled = selection.active) { viewModel.exitSelection() }

    // Reading this in composition is what makes the FAB yield below.
    val snackbarShowing = snackbarHostState.currentSnackbarData != null
    // Where the compose action lives: the WINDOW height decides, never the
    // orientation (a tablet in landscape is not short; a phone in portrait
    // split-screen is) - see InboxFabPlacement for the measured geometry.
    // containerSize is the app's own window, so multi-window is covered.
    val windowHeight =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        }
    val fabPlacement = InboxFabPlacement.placement(windowHeight)
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        topBar = {
            // ONE header: the bar collapses as the list scrolls and the
            // category tabs stay pinned under it (v0.2.0) - they used to be
            // the list's first item and scrolled away with it. Selection mode
            // keeps the same LargeTopAppBar and scroll state, so entering it
            // never changes the header's height (no layout shift).
            Column {
                if (selection.active) {
                    InboxSelectionBar(
                        scrollBehavior = scrollBehavior,
                        selection = selection,
                        allSelectedPinned = allSelectedPinned,
                        // Single-item-only actions from the old long-press sheet
                        // live in the overflow when exactly one thread is selected.
                        singleItem =
                            if (selection.count == 1) {
                                items.itemSnapshotList.items.firstOrNull {
                                    it.message.threadId == selection.selected.first()
                                }
                            } else {
                                null
                            },
                        onClose = viewModel::exitSelection,
                        onDelete = { confirmDelete = true },
                        onArchive = viewModel::archiveSelected,
                        onToggleRead = viewModel::toggleReadSelected,
                        onTogglePin = viewModel::togglePinSelected,
                        onSelectAll = viewModel::selectAll,
                        onMarkSpam = viewModel::markSelectedSpam,
                        onNotSpam = viewModel::markSelectedNotSpam,
                        onClearChoice = viewModel::clearSelectedChoice,
                        singleItemMuted =
                            selection.count == 1 &&
                                items.itemSnapshotList.items
                                    .firstOrNull { it.message.threadId == selection.selected.first() }
                                    ?.let(state::isMuted) == true,
                        onBlock = { sender ->
                            viewModel.block(sender)
                            viewModel.exitSelection()
                        },
                        onToggleMute = { sender ->
                            viewModel.toggleMute(sender)
                            viewModel.exitSelection()
                        },
                        onAlwaysSortAs = { sender, body ->
                            // Selection stays until the dialog saves (see onSaved):
                            // a Cancel returns the user to the rows they had picked.
                            senderRuleTarget = sender to body
                        },
                    )
                } else {
                    LargeTopAppBar(
                        title = {
                            // "Unread only" is a view mode, not a category: it
                            // shares the title LINE (never the pill row, where it
                            // read as one more mutually exclusive chip) and leaves
                            // with the expanded title as the bar collapses - see
                            // TitleCollapse. The user can hide it in Settings
                            // (issue #49); counts and badges are unaffected.
                            // Gated on the LOADED state first (issue #63): before the
                            // first settings read, showUnreadToggle and totalUnread
                            // are the class defaults, not the user's - a cold start
                            // used to show a countless switch the user may have
                            // hidden, then swap it. Until then the title stands alone.
                            ScrollToTopTitle(
                                scrollBehavior = scrollBehavior,
                                listState = listState,
                                expandedTrailing =
                                    if (!state.loaded) {
                                        null
                                    } else if (state.showUnreadToggle) {
                                        {
                                            UnreadSwitch(
                                                unreadOnly = state.filter.unreadOnly,
                                                totalUnread = state.totalUnread,
                                                onToggleUnread = viewModel::toggleUnread,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                            )
                        },
                        actions = {
                            // In a SHORT window the FAB would float over the
                            // first banner's Copy and X (InboxFabPlacement), so
                            // the compose action lives here instead - first, as
                            // the tab's primary action, before Search and Settings.
                            if (fabPlacement == FabPlacement.APP_BAR) {
                                TooltipIconButton(
                                    label = stringResource(R.string.action_compose),
                                    onClick = onCompose,
                                    icon = Icons.Outlined.Edit,
                                )
                            }
                            SearchSettingsActions(onSearch = onSearch, onSettings = onSettings)
                        },
                        scrollBehavior = scrollBehavior,
                    )
                }
                // Issue #63: like the body, the tabs wait for the settings read.
                if (state.loaded && !state.tabsAtBottom) {
                    PinnedUnderTitleBar(scrollBehavior) {
                        InboxTabs(
                            state = state,
                            viewModel = viewModel,
                            onEditCategories = onEditCategories,
                            onOpenSpamChoices = onOpenSpamChoices,
                        )
                    }
                }
            }
        },
        bottomBar = {
            // The thumb-reach option: the tabs dock at the bottom of the
            // inbox, directly above the navigation bar. Material's bottom-bar
            // insets apply only when the shell shows no navigation bar (it
            // consumes them otherwise), so the row never sits under the
            // system gesture area.
            if (state.loaded && state.tabsAtBottom) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Box(Modifier.windowInsetsPadding(BottomAppBarDefaults.windowInsets)) {
                        InboxTabs(
                            state = state,
                            viewModel = viewModel,
                            onEditCategories = onEditCategories,
                            onOpenSpamChoices = onOpenSpamChoices,
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            // Material stacks the snackbar ABOVE the FAB so the FAB cannot
            // cover its action, which on a tall screen pushes "Undo" towards
            // the middle. The FAB steps aside for the few seconds a snackbar
            // is up instead: composing a new message is never the urgent
            // action while an undo is still on offer, and the snackbar then
            // sits at the bottom where it is expected.
            // In a short window there is no FAB at all - the compose action
            // is in the app bar above (InboxFabPlacement).
            if (!selection.active && !snackbarShowing && fabPlacement == FabPlacement.FLOATING) {
                FloatingActionButton(onClick = onCompose) {
                    Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.action_compose))
                }
            }
        },
    ) { padding ->
        // Deliberately no pull-to-refresh: the gesture triggered a full
        // recategorization inline, which hung the UI on large inboxes.
        // Re-sorting is available via Settings → Messages → Sort messages again, which
        // runs in a WorkManager worker with progress.
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            val emptyLoaded = items.loadState.refresh is LoadState.NotLoading && items.itemCount == 0
            // See PagedListRestore: a first measure without the threads would
            // clamp the restored scroll position to the banners and pill row.
            val awaitingFirstPage = listState.awaitingFirstPage(items)
            // Under a floating FAB every row - the last conversation, a
            // second stacked banner - can be scrolled clear of it
            // (InboxFabPlacement.ListClearance); with the action in the app
            // bar nothing floats and nothing is reserved.
            val listClearance = PaddingValues(bottom = InboxFabPlacement.listBottomPadding(fabPlacement))
            // Issue #63: until the settings have been READ, the whole body is
            // preference-derived defaults (the built-in pill set, an Unread
            // switch that may be hidden, swipe actions, the OTP banner's
            // handled id, avatars) - so nothing below composes. The bar and
            // the FAB above are stable chrome and stay; the body is simply
            // blank, NOT a spinner: the settings read completes within a
            // frame or two, so an indicator would itself flash (the shell
            // makes the same call while onboardingComplete is unknown). The
            // settled screen is not delayed - the first real emission was
            // already the moment the pills became the user's.
            if (!state.loaded) {
                // Settings not read yet: the body stays quiet (see above).
            } else if (emptyLoaded && state.filter == InboxFilterState()) {
                EmptyState(
                    icon = Icons.Outlined.Inbox,
                    title = stringResource(R.string.inbox_empty_title),
                    subtitle = stringResource(R.string.inbox_empty_subtitle),
                )
            } else if (!awaitingFirstPage) {
                LazyColumn(state = listState, modifier = listModifier, contentPadding = listClearance) {
                    // Top banners in the PINNED precedence order (OTP >
                    // default-SMS > contacts > sorting) - the enum order IS
                    // the on-screen order; see InboxBannerSlot.
                    for (slot in InboxBannerSlot.entries) {
                        when (slot) {
                            InboxBannerSlot.OTP -> {
                                state.latestOtp?.let { otp ->
                                    item(key = "otp_banner") {
                                        OtpBanner(
                                            code = otp.code,
                                            senderName = otp.senderName,
                                            displaySize = state.otpDisplaySize,
                                            onCopied = {
                                                viewModel.markOtpHandled(otp.messageId)
                                                scope.launch { snackbarHostState.showSnackbar(otpCopiedMessage) }
                                            },
                                            onDismiss = { viewModel.markOtpHandled(otp.messageId) },
                                            onOpenMessage = { onOpenMessage(otp.threadId, otp.messageId) },
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }

                            InboxBannerSlot.DEFAULT_SMS -> {
                                if (defaultSmsBanner.visible) {
                                    item(key = "default_sms_banner") {
                                        DefaultSmsBanner(
                                            onSetDefault = {
                                                defaultSmsLauncher.launch(DefaultSmsAppHelper.createRequestIntent(context))
                                            },
                                            onDismiss = defaultSmsBanner::dismiss,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }

                            InboxBannerSlot.CONTACTS_PERMISSION -> {
                                if (!contactsPermission.status.isGranted) {
                                    item(key = "contacts_permission") {
                                        ContactsPermissionBanner(
                                            onGrant = { contactsPermission.launchPermissionRequest() },
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }

                            InboxBannerSlot.SORTING -> {
                                state.sortingBanner?.let { sorting ->
                                    item(key = "sorting_banner") {
                                        SortingProgressBanner(
                                            banner = sorting,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (emptyLoaded) {
                        item(key = "empty_filter") {
                            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    text = stringResource(R.string.inbox_empty_filtered),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    items(
                        count = items.itemCount,
                        key = items.itemKey { it.message.id },
                        contentType = { "thread" },
                    ) { index ->
                        // Placeholders are on (see InboxViewModel.pagedItems): a
                        // row outside the loaded window is null and keeps a
                        // row's height - see PagedListRestore.
                        val item = items[index]
                        if (item == null) {
                            PagedRowPlaceholder()
                            return@items
                        }
                        val threadId = item.message.threadId
                        val selected = selection.isSelected(threadId)
                        SwipeableMessageItem(
                            // Swipes are disabled entirely while selecting.
                            startAction = if (selection.active) SwipeAction.NONE else state.swipeStart,
                            endAction = if (selection.active) SwipeAction.NONE else state.swipeEnd,
                            deadZone = state.swipeDeadZone,
                            enabled = state.swipeActionsEnabled,
                            onAction = { action ->
                                when (action) {
                                    SwipeAction.ARCHIVE -> {
                                        viewModel.archive(item.message.id)
                                    }

                                    SwipeAction.DELETE -> {
                                        viewModel.delete(item.message.id)
                                    }

                                    SwipeAction.TOGGLE_READ -> {
                                        viewModel.markRead(item.message.id, read = !item.message.isRead)
                                    }

                                    SwipeAction.NONE -> {
                                        Unit
                                    }
                                }
                            },
                        ) {
                            InboxRow(
                                item = item,
                                richAvatars = state.richAvatars,
                                // From the row's own pager emission, never the live filter (atomic pill switch).
                                showCategoryTag = item.showCategoryTag,
                                selected = selected,
                                // Read only for a LOADED row: the null
                                // placeholder above returned before this, so
                                // a row whose page is still loading never
                                // asks for a mute state or flashes the glyph.
                                muted = state.isMuted(item),
                                onClick = {
                                    if (selection.active) {
                                        viewModel.toggleSelection(threadId)
                                    } else {
                                        viewModel.markRead(item.message.id, read = true)
                                        onOpenThread(threadId)
                                    }
                                },
                                onLongClick = { viewModel.enterSelection(threadId) },
                            )
                        }
                    }
                }
            }
        }
    }

    markAllReadPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::dismissMarkAllRead,
            title = { Text(stringResource(R.string.category_menu_mark_all_read_title)) },
            text = {
                Text(
                    resources.getQuantityString(
                        R.plurals.category_menu_mark_all_read_body,
                        prompt.conversations,
                        stringResource(prompt.pill.labelRes()),
                        prompt.conversations,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmMarkAllRead) {
                    Text(stringResource(R.string.category_menu_mark_all_read_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissMarkAllRead) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (confirmDelete) {
        DeleteConfirmationDialog(
            title = stringResource(R.string.selection_delete_threads_title),
            text =
                stringResource(
                    DeleteConfirmationText.bodyRes(DeleteConfirmationText.Target.CONVERSATIONS, state.recycleBinEnabled),
                    selection.count,
                ),
            onConfirm = {
                confirmDelete = false
                viewModel.deleteSelected()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * Contextual top bar shown while thread multi-select is active. Layout is
 * fixed by [SelectionBarLayout]: three inline icons plus one overflow menu,
 * so the "N selected" title stays fully visible even at six digits.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxSelectionBar(
    /** The inbox bar's own scroll behavior: same bar, same height, no shift on entering selection. */
    scrollBehavior: TopAppBarScrollBehavior,
    selection: SelectionState<Long>,
    allSelectedPinned: Boolean,
    singleItem: InboxItem?,
    /** Whether [singleItem]'s sender is muted - flips the Mute entry to Unmute. */
    singleItemMuted: Boolean,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    onArchive: () -> Unit,
    onToggleRead: () -> Unit,
    onTogglePin: () -> Unit,
    onSelectAll: () -> Unit,
    onMarkSpam: () -> Unit,
    onNotSpam: () -> Unit,
    onClearChoice: () -> Unit,
    onBlock: (sender: String) -> Unit,
    onToggleMute: (sender: String) -> Unit,
    onAlwaysSortAs: (sender: String, body: String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    LargeTopAppBar(
        title = {
            // Collapsed row: titleMedium + single line - at the default
            // titleLarge a six-digit "999999 selected" wrapped out of view
            // next to the four action slots (measured on a 411dp-wide
            // display). The expanded row has the full width to itself.
            val rowStyle = LocalTextStyle.current
            Text(
                text = stringResource(R.string.selection_count, selection.count),
                style =
                    if (TitleCollapse.isExpandedRow(
                            rowStyle,
                            MaterialTheme.typography,
                        )
                    ) {
                        rowStyle
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            TooltipIconButton(
                label = stringResource(R.string.action_exit_selection),
                onClick = onClose,
                icon = Icons.Outlined.Close,
            )
        },
        actions = {
            // Inline trio, most-used first (SelectionBarLayout.inlineActions).
            TooltipIconButton(
                label = stringResource(R.string.action_mark_read_unread),
                onClick = onToggleRead,
                icon = Icons.Outlined.MarkEmailRead,
            )
            TooltipIconButton(
                label = stringResource(R.string.action_archive),
                onClick = onArchive,
                icon = Icons.Outlined.Archive,
            )
            TooltipIconButton(
                label = stringResource(R.string.ui_action_delete),
                onClick = onDelete,
                icon = Icons.Outlined.Delete,
            )
            TooltipIconButton(
                label = stringResource(R.string.action_more_options),
                onClick = { menuOpen = true },
                icon = Icons.Outlined.MoreVert,
            )
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                // Entries and their single-thread gating come from the layout
                // object (SelectionBarLayoutTest), never re-decided here.
                val overflow =
                    SelectionBarLayout.overflowActions(
                        allSelectedPinned = allSelectedPinned,
                        singleThread = singleItem != null,
                        singleThreadMuted = singleItemMuted,
                    )
                overflow.forEach { action ->
                    when (action) {
                        // Pin flips to Unpin only when EVERY selected thread is
                        // already pinned; a mixed selection pins the rest.
                        SelectionAction.PIN, SelectionAction.UNPIN -> {
                            val unpin = action == SelectionAction.UNPIN
                            DropdownMenuItem(
                                text = { Text(stringResource(if (unpin) R.string.action_unpin else R.string.action_pin)) },
                                leadingIcon = {
                                    Icon(
                                        if (unpin) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    onTogglePin()
                                },
                            )
                        }

                        SelectionAction.SELECT_ALL -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_select_all)) },
                                leadingIcon = { Icon(Icons.Outlined.SelectAll, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onSelectAll()
                                },
                            )
                        }

                        // One toggle, labelled by the current state: a muted
                        // thread offers Unmute, any other offers Mute.
                        SelectionAction.MUTE, SelectionAction.UNMUTE -> {
                            val unmute = action == SelectionAction.UNMUTE
                            DropdownMenuItem(
                                text = {
                                    Text(stringResource(if (unmute) R.string.action_unmute_sender else R.string.action_mute_sender))
                                },
                                leadingIcon = {
                                    Icon(
                                        if (unmute) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    singleItem?.let { onToggleMute(it.message.sender) }
                                },
                            )
                        }

                        SelectionAction.BLOCK -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_block_sender)) },
                                leadingIcon = { Icon(Icons.Outlined.Block, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    singleItem?.let { onBlock(it.message.sender) }
                                },
                            )
                        }

                        SelectionAction.ALWAYS_SORT_AS -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_always_sort_as)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    singleItem?.let { onAlwaysSortAs(it.message.sender, it.message.body) }
                                },
                            )
                        }

                        // Inline-only actions never reach the overflow.
                        SelectionAction.TOGGLE_READ, SelectionAction.ARCHIVE, SelectionAction.DELETE -> {
                            Unit
                        }
                    }
                }
                // Manual verdicts apply to every message of the selected conversations.
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.verdict_mark_spam)) },
                    leadingIcon = { Icon(Icons.Outlined.Report, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onMarkSpam()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.verdict_not_spam)) },
                    leadingIcon = { Icon(Icons.Outlined.CheckCircleOutline, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onNotSpam()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.verdict_clear_choice)) },
                    leadingIcon = { Icon(Icons.Outlined.Clear, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onClearChoice()
                    },
                )
            }
        },
        scrollBehavior = scrollBehavior,
    )
}

/**
 * Persistent warning shown while Jubudu is not the default SMS app:
 * without the role, new incoming messages never reach the app. Inline (not
 * a snackbar), dismissible for the session only.
 */
@Composable
private fun DefaultSmsBanner(
    onSetDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.inbox_default_sms_banner),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                TextButton(onClick = onSetDefault) {
                    Text(stringResource(R.string.onboarding_set_default))
                }
            }
            TooltipIconButton(
                label = stringResource(R.string.inbox_default_sms_dismiss),
                onClick = onDismiss,
                icon = Icons.Outlined.Close,
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

/** Compact prompt shown while READ_CONTACTS is missing. */
@Composable
private fun ContactsPermissionBanner(
    onGrant: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Contacts,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.inbox_contacts_permission),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onGrant) {
                Text(stringResource(R.string.inbox_contacts_grant))
            }
        }
    }
}

/**
 * Compact progress banner for the AUTOMATIC post-update re-sort - it
 * explains a sort the user did not ask for. Mirrors the Settings row's
 * progress (same worker progress data); indeterminate until the total is
 * known. Manual sorts never show it (see [SortingBannerPolicy]).
 */
@Composable
private fun SortingProgressBanner(
    banner: SortingBanner,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(R.string.inbox_sorting_banner),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(8.dp))
            if (banner.total > 0) {
                LinearProgressIndicator(
                    progress = { banner.processed.toFloat() / banner.total },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * The "Unread" view-mode switch that ends the title line of the expanded app
 * bar. A labeled [Switch] (not a [FilterChip]) so it reads as a mode toggle
 * that composes with the pills, rather than one more mutually-exclusive
 * category; the label carries the total unread count the old pill's badge
 * used to show. Labeled, so it needs no long-press tooltip. The label style
 * is set explicitly because the title slot provides the headline style.
 */
@Composable
private fun UnreadSwitch(
    unreadOnly: Boolean,
    totalUnread: Int,
    onToggleUnread: () -> Unit,
) {
    Row(
        // One semantics node (Switch's own onCheckedChange is null below):
        // TalkBack reads "Unread · N, switch, on/off" as a single control.
        modifier =
            Modifier.toggleable(
                value = unreadOnly,
                role = Role.Switch,
                onValueChange = { onToggleUnread() },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text =
                if (totalUnread > 0) {
                    stringResource(R.string.inbox_unread_toggle_count, totalUnread)
                } else {
                    stringResource(R.string.filter_unread)
                },
            style = MaterialTheme.typography.labelLarge,
        )
        Switch(checked = unreadOnly, onCheckedChange = null)
    }
}

/**
 * The category tabs as the header shows them - pinned under the title bar or
 * docked at the bottom ([InboxUiState.tabsAtBottom]); never a list item, so
 * they stay on screen while the list scrolls.
 */
@Composable
private fun InboxTabs(
    state: InboxUiState,
    viewModel: InboxViewModel,
    onEditCategories: () -> Unit,
    onOpenSpamChoices: () -> Unit,
) {
    // Every pill hidden = no row at all (see InboxPillConfig).
    if (state.pills.showsRow) {
        FilterChipRow(
            swipeEnabled = state.swipeBetweenCategories && state.swipeActionsEnabled,
            onSwipe = viewModel::swipeCategory,
            onRename = viewModel::renamePill,
            onSetIcon = viewModel::setPillIcon,
            onMove = viewModel::movePill,
            onEditCategories = onEditCategories,
            filter = state.filter,
            unreadCounts = state.unreadCounts,
            pills = state.pills,
            onSelectPill = viewModel::selectPill,
            onMarkAllRead = viewModel::requestMarkAllRead,
            markableConversations = viewModel::markableConversations,
            onHidePill = viewModel::hidePill,
            onOpenSpamChoices = onOpenSpamChoices,
        )
    }
}

/**
 * The pill row: the user's VISIBLE pills in their order, each under its
 * display label. Selection and keys go by [InboxPill] identity, never by
 * label, so a renamed pill filters exactly what it did before. The scam pill
 * carries no badge: unread counts are per category, and it spans them.
 */
@Composable
private fun FilterChipRow(
    swipeEnabled: Boolean,
    onSwipe: (Boolean) -> Unit,
    onRename: (InboxPill, String) -> Unit,
    onSetIcon: (InboxPill, PillIcon) -> Unit,
    onMove: (InboxPill, Int) -> Unit,
    onEditCategories: () -> Unit,
    filter: InboxFilterState,
    unreadCounts: Map<Category, Int>,
    pills: InboxPillConfig,
    onSelectPill: (InboxPill) -> Unit,
    onMarkAllRead: (InboxPill) -> Unit,
    markableConversations: suspend (InboxPill) -> Int,
    onHidePill: (InboxPill) -> Unit,
    onOpenSpamChoices: () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // A swipe between categories (or any other change of the selected tab)
    // brings that tab into view: the row used to stay where it was and the
    // selected tab could sit off screen.
    val rowState = rememberLazyListState()
    LaunchedEffect(filter.pill, pills.visible) {
        // No pill selected (All) leads the row from its start.
        rowState.revealTab(filter.pill?.let(pills.visible::indexOf) ?: 0)
    }
    // F22: with row swipe actions ON, swiping between categories works on the chip bar only.
    LazyRow(
        state = rowState,
        modifier = Modifier.categorySwipe(swipeEnabled, onSwipe),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(pills.visible, key = { it.name }) { pill ->
            val count = unreadCounts[pill.category] ?: 0
            var menuOpen by remember { mutableStateOf(false) }
            // Menu entry enablement comes from the SAME query the action runs,
            // evaluated when the menu opens - not from the badge, which only
            // counts conversations whose newest message is unread.
            var markable by remember { mutableStateOf<Int?>(null) }
            LaunchedEffect(menuOpen) { if (menuOpen) markable = markableConversations(pill) }
            // Long-press opens the category menu; a plain tap still selects
            // the pill. FilterChip swallows its own press events, so a
            // transparent overlay owns tap AND long-press for pointer input
            // (sharing the chip's interaction source, no indication of its
            // own: the chip's rounded ripple shows). For accessibility the
            // overlay is invisible and unfocusable; the chip itself is the
            // one node and carries the long-click as a labelled action.
            var renaming by remember { mutableStateOf(false) }
            var choosingIcon by remember { mutableStateOf(false) }
            val interaction = remember { MutableInteractionSource() }
            val optionsLabel = stringResource(R.string.category_menu_actions_label)
            Box {
                FilterChip(
                    selected = filter.pill == pill,
                    onClick = { onSelectPill(pill) },
                    interactionSource = interaction,
                    modifier =
                        Modifier.semantics {
                            onLongClick(label = optionsLabel) {
                                menuOpen = true
                                true
                            }
                        },
                    label = { Text(pill.displayLabel(pills.names)) },
                    leadingIcon = pills.icons[pill]?.vector()?.let { vector -> { Icon(vector, contentDescription = null) } },
                    trailingIcon =
                        if (count > 0) {
                            { Badge { Text(count.toString()) } }
                        } else {
                            null
                        },
                )
                Box(
                    Modifier
                        .matchParentSize()
                        .clearAndSetSemantics { }
                        .focusProperties { canFocus = false }
                        .combinedClickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = { onSelectPill(pill) },
                            onLongClick = { menuOpen = true },
                        ),
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_mark_all_read)) },
                        enabled = (markable ?: 0) > 0,
                        leadingIcon = { Icon(Icons.Outlined.MarkEmailRead, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onMarkAllRead(pill)
                        },
                    )
                    if (pill.category == Category.SPAM) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.verdict_open_inventory)) },
                            leadingIcon = { Icon(Icons.Outlined.Report, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onOpenSpamChoices()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_rename)) },
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            renaming = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_change_icon)) },
                        leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            choosingIcon = true
                        },
                    )
                    // "Left"/"right" are screen directions: in RTL the earlier tab is on the right.
                    val leftDelta = if (rtl) 1 else -1
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_move_left)) },
                        enabled = CategoryTabs.canMove(pills.ordered, pills.hidden, pill, leftDelta),
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onMove(pill, leftDelta)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_move_right)) },
                        enabled = CategoryTabs.canMove(pills.ordered, pills.hidden, pill, -leftDelta),
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onMove(pill, -leftDelta)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_edit)) },
                        leadingIcon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onEditCategories()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.category_menu_hide)) },
                        leadingIcon = { Icon(Icons.Outlined.VisibilityOff, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onHidePill(pill)
                        },
                    )
                }
            }
            if (renaming) {
                PillRenameDialog(
                    current = pills.names[pill].orEmpty(),
                    onConfirm = {
                        onRename(pill, it)
                        renaming = false
                    },
                    onDismiss = { renaming = false },
                )
            }
            if (choosingIcon) {
                PillIconDialog(
                    current = pills.icons[pill] ?: PillIcon.DEFAULT,
                    onPick = {
                        onSetIcon(pill, it)
                        choosingIcon = false
                    },
                    onDismiss = { choosingIcon = false },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InboxRow(
    item: InboxItem,
    richAvatars: Boolean,
    showCategoryTag: Boolean,
    selected: Boolean,
    /** Draws the muted-bell glyph: the visible reason this thread never notifies. */
    muted: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val message = item.message
    val unread = !message.isRead
    val rowStyle = LocalViewOptions.current.rowStyle()
    val timeText = rowTimeText(message.timestamp, item.timeLabel)
    ListItem(
        modifier =
            Modifier.combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = stringResource(R.string.inbox_row_actions),
            ),
        colors =
            ListItemDefaults.colors(
                containerColor =
                    if (selected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
            ),
        leadingContent = {
            if (selected) {
                // Same size as the avatar it replaces: the row keeps its layout when selected.
                SelectedCheckAvatar(size = rowStyle.avatarSizeDp.dp)
            } else if (rowStyle.showAvatar) {
                SenderAvatar(
                    size = rowStyle.avatarSizeDp.dp,
                    name = item.display.name,
                    richAvatars = richAvatars,
                    photoUri = item.display.photoUri,
                    isKnownSender = item.display.isKnownSender,
                    glyph = item.glyph,
                )
            }
        },
        headlineContent = {
            Text(
                text = item.display.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Column {
                val draft = item.draftText
                if (draft != null) {
                    // Draft preview replaces the last-message snippet (mail-app
                    // convention); the tertiary tone marks it as YOUR unsent
                    // text, not an incoming message. Presence never bolds the
                    // row or moves it - unread/sort come from messages only.
                    Text(
                        text = stringResource(R.string.inbox_draft_preview, PreviewText.flatten(draft)),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                } else {
                    val snippet =
                        PreviewText.flatten(
                            MmsSnippet.overrideRes(message)?.let { stringResource(it) } ?: MissedCallDisplay.previewText(message.body),
                        )
                    Text(
                        // MMS rows may have no body text: the shared snippet
                        // helper labels image-only messages ("📷 Photo") and
                        // pending/failed downloads.
                        text = PreviewText.isolateNumberGroups(highlighted(snippet, message.extractedOtp, rowStyle.highlight)),
                        // The snippet reads in its own direction (GitHub #139),
                        // across the FULL row width: a box only as wide as
                        // its text put short Persian previews partway across.
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium.merge(MessageTextDirection.style),
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = rowStyle.previewMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (showCategoryTag && rowStyle.showCategoryTag) {
                    Spacer(Modifier.height(4.dp))
                    CategoryBadge(category = message.category)
                }
            }
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (muted) {
                        // The shared muted glyph (same icon and label as the
                        // conversation title bar): the visible reason this
                        // thread is quiet - see MutedIndicator.
                        MutedIndicatorIcon(size = MutedIndicator.InboxRowSize)
                        Spacer(Modifier.width(4.dp))
                    }
                    if (item.pinned) {
                        Icon(
                            Icons.Outlined.PushPin,
                            contentDescription = stringResource(R.string.inbox_pinned),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelMedium,
                        color =
                            if (unread) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
                if (unread) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier.size(10.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                    ) {}
                }
            }
        },
    )
}

/** Check-mark avatar replacing the sender avatar on selected rows. */
@Composable
private fun SelectedCheckAvatar(size: Dp) {
    Surface(
        modifier = Modifier.size(size),
        shape = AvatarDefaults.shape,
        color = MaterialTheme.colorScheme.primary,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = stringResource(R.string.selection_selected),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}
