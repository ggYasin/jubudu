package app.jubudu.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Recycling
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.data.prefs.BlockedKeywords
import app.jubudu.domain.model.BinRetention
import app.jubudu.domain.model.DelayedSendDelay
import app.jubudu.domain.model.MessageSortOrder
import app.jubudu.ui.components.SenderAvatar
import app.jubudu.ui.composemsg.ContactSuggestion
import app.jubudu.ui.conversation.ConversationSelectionBarLayout
import app.jubudu.ui.conversation.MessageSelectionAction
import kotlinx.coroutines.delay

/** Rows of the Messages section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.messagesRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.ARCHIVED -> {
            val archivedSummary = stringResource(R.string.settings_archived_summary)
            SettingsRowEntry(section, title, archivedSummary) {
                ActionRow(
                    icon = Icons.Outlined.Archive,
                    title = title,
                    subtitle = archivedSummary,
                    onClick = onArchived,
                )
            }
        }

        // Tap opens the bin (like Archived); the trailing switch flips
        // the behaviour of committed deletes. Retention is fixed at 30
        // days, stated in the summary.
        SettingsItem.RECYCLE_BIN -> {
            val binSummary =
                stringResource(
                    if (state.recycleBinEnabled) {
                        R.string.settings_recycle_bin_summary_on
                    } else {
                        R.string.settings_recycle_bin_summary_off
                    },
                )
            SettingsRowEntry(section, title, binSummary) {
                NavigableToggleRow(
                    icon = Icons.Outlined.Recycling,
                    title = title,
                    subtitle = binSummary,
                    checked = state.recycleBinEnabled,
                    onClick = onRecycleBin,
                    onToggle = viewModel::setRecycleBinEnabled,
                )
            }
        }

        SettingsItem.BLOCK_LIST -> {
            row(
                section,
                title,
                stringResource(
                    R.string.settings_block_list_summary_with_keywords,
                    state.blockedSenders.size,
                    state.blockedKeywords.size,
                ),
            ) {
                openDialog(SettingsDialog.BLOCK_LIST)
            }
        }

        SettingsItem.MUTED_SENDERS -> {
            row(
                section,
                title,
                pluralStringResource(
                    R.plurals.settings_muted_senders_summary,
                    state.mutedSenders.size,
                    state.mutedSenders.size,
                ),
            ) {
                openDialog(SettingsDialog.MUTED_SENDERS)
            }
        }

        SettingsItem.STRIP_ACCENTS -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_strip_accents_summary),
                checked = state.stripAccents,
                onToggle = viewModel::setStripAccents,
            )
        }

        SettingsItem.MMS_SENDING -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_mms_sending_summary),
                checked = state.mmsSendingEnabled,
                onToggle = viewModel::setMmsSendingEnabled,
            )
        }

        SettingsItem.DELAYED_SEND -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_delayed_send_summary),
                checked = state.delayedSendEnabled,
                onToggle = viewModel::setDelayedSendEnabled,
            )
        }

        SettingsItem.DELAYED_SEND_DELAY -> {
            row(section, title, delayedSendDelayLabel(state.delayedSendDelay)) {
                openDialog(SettingsDialog.DELAYED_SEND_DELAY)
            }
        }

        SettingsItem.SHOW_EXTRACTED_DETAILS -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_show_transaction_details_summary),
                checked = state.showTransactionDetails,
                onToggle = viewModel::setShowTransactionDetails,
            )
        }

        SettingsItem.MESSAGE_SORT_ORDER -> {
            row(section, title, messageSortOrderLabel(state.messageSortOrder)) {
                openDialog(SettingsDialog.MESSAGE_SORT_ORDER)
            }
        }

        SettingsItem.SELECTION_ACTION_ORDER -> {
            val actions by viewModel.selectionActions.collectAsStateWithLifecycle()
            row(section, title, selectionActionOrderSummary(actions.ordered)) {
                openDialog(SettingsDialog.SELECTION_ACTION_ORDER)
            }
        }

        // Direct call (opt-in, default OFF): governs BOTH Call
        // surfaces - the conversation title bar and the
        // notification action - through one DirectCall mapping.
        // Switching on goes through the CALL_PHONE request
        // (SettingsRowsHost); the checked state is the stored value,
        // which the ViewModel keeps in step with the grant.
        SettingsItem.DIRECT_CALL -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_direct_call_summary),
                checked = state.directCall,
                onToggle = onDirectCall,
            )
        }

        SettingsItem.BIN_RETENTION -> {
            val retentionLabel = binRetentionLabel(state.binRetention)
            val retentionSummary =
                if (state.recycleBinEnabled) {
                    retentionLabel
                } else {
                    stringResource(R.string.settings_bin_retention_summary_bin_off, retentionLabel)
                }
            row(section, title, retentionSummary) {
                openDialog(SettingsDialog.BIN_RETENTION)
            }
        }

        SettingsItem.SORT_AGAIN -> {
            val sortSummary = stringResource(R.string.settings_sort_again_summary)
            SettingsRowEntry(section, title, sortSummary) {
                val sort = state.sortProgress
                if (sort != null) {
                    // Running: determinate inline progress with "x of y", re-trigger
                    // disabled (row is not clickable), and a cancel affordance.
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_sort_running)) },
                        supportingContent = {
                            Column {
                                LinearProgressIndicator(
                                    progress = { if (sort.total > 0) sort.processed / sort.total.toFloat() else 0f },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                )
                                Text(
                                    text =
                                        stringResource(
                                            R.string.settings_sort_progress,
                                            sort.processed,
                                            sort.total,
                                        ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        trailingContent = {
                            TextButton(onClick = viewModel::cancelSort) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        },
                    )
                } else {
                    // Same convention as "Clear older OTPs": one-shot
                    // ACTION rows get a leading icon; preference and
                    // navigation rows stay plain.
                    ActionRow(
                        icon = Icons.Outlined.Refresh,
                        title = title,
                        subtitle = sortSummary,
                        onClick = { openDialog(SettingsDialog.SORT_CONFIRM) },
                    )
                }
            }
        }

        // Delete guard (default ON). Turning it OFF is the risky direction:
        // it goes through a confirmation dialog (KEEP_PROVIDER_OFF_CONFIRM)
        // saying deletions will then also remove messages from the phone's
        // SMS store. Turning it ON needs no confirmation.
        SettingsItem.KEEP_PROVIDER_MESSAGES -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_keep_provider_messages_summary),
                checked = state.keepProviderMessages,
                onToggle = { on ->
                    if (on) viewModel.setKeepProviderMessages(true) else openDialog(SettingsDialog.KEEP_PROVIDER_OFF_CONFIRM)
                },
            )
        }

        // ONE switch for every surface the conversation shortcuts
        // feed - the launcher menu AND the share sheet's direct-share
        // row - because they are the same ShortcutInfoCompat objects:
        // a shortcut is either published (and then the launcher has
        // its name and photo) or it is not, so the two cannot be
        // split without lying about one of them. The summary says
        // plainly what is handed over (names and photos, visible to
        // anyone holding the phone) and what is never handed over,
        // in both states.
        SettingsItem.CONVERSATION_SHORTCUTS -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.conversationShortcuts) {
                            R.string.settings_conversation_shortcuts_on
                        } else {
                            R.string.settings_conversation_shortcuts_off
                        },
                    ),
                checked = state.conversationShortcuts,
                onToggle = viewModel::setConversationShortcuts,
            )
        }

        else -> {
            error("Not a Messages row: $item")
        }
    }

/** Dialogs opened from the Messages section's rows. */
@Composable
internal fun SettingsContext.messagesDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.SELECTION_ACTION_ORDER -> {
            // The conversation selection bar's actions (issue #61), ordered
            // by the SAME dialog as the pills: order only, nothing hidden,
            // the first INLINE_SLOTS sit inline and the rest overflow.
            val actions by viewModel.selectionActions.collectAsStateWithLifecycle()
            PillOrderDialog(
                title = stringResource(R.string.settings_selection_action_order),
                order = actions.ordered,
                label = { stringResource(it.labelRes()) },
                onOrderChange = viewModel::setSelectionActionOrder,
                onReset = {
                    viewModel.resetSelectionActionOrder()
                    dialog = null
                },
                onDismiss = { dialog = null },
                hint = stringResource(R.string.selection_action_order_drag_hint),
            )
        }

        SettingsDialog.BIN_RETENTION -> {
            RadioDialog(
                title = stringResource(R.string.settings_bin_retention),
                options = BinRetention.entries.map { it to binRetentionLabel(it) },
                selected = state.binRetention,
                onSelect = {
                    viewModel.setBinRetention(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.DELAYED_SEND_DELAY -> {
            RadioDialog(
                title = stringResource(R.string.settings_delayed_send_delay),
                options = DelayedSendDelay.entries.map { it to delayedSendDelayLabel(it) },
                selected = state.delayedSendDelay,
                onSelect = {
                    viewModel.setDelayedSendDelay(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.MESSAGE_SORT_ORDER -> {
            RadioDialog(
                title = stringResource(R.string.settings_message_sort_order),
                options = MessageSortOrder.entries.map { it to messageSortOrderLabel(it) },
                selected = state.messageSortOrder,
                onSelect = {
                    viewModel.setMessageSortOrder(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.BLOCK_LIST -> {
            BlockListDialog(
                blocked = state.blockedSenders,
                blockedKeywords = state.blockedKeywords,
                senderSuggestions = senderSuggestions,
                onSenderQueryChange = viewModel::onSenderQueryChange,
                onClearSenderSuggestions = viewModel::clearSenderSuggestions,
                onBlock = viewModel::blockSender,
                onUnblock = viewModel::unblockSender,
                onAddKeyword = viewModel::addBlockedKeyword,
                onRemoveKeyword = viewModel::removeBlockedKeyword,
                onDismiss = {
                    viewModel.clearSenderSuggestions()
                    dialog = null
                },
            )
        }

        SettingsDialog.MUTED_SENDERS -> {
            MutedSendersDialog(
                muted = state.mutedSenders,
                senderSuggestions = senderSuggestions,
                onSenderQueryChange = viewModel::onSenderQueryChange,
                onClearSenderSuggestions = viewModel::clearSenderSuggestions,
                onMute = viewModel::muteSender,
                onUnmute = viewModel::unmuteSender,
                onDismiss = {
                    viewModel.clearSenderSuggestions()
                    dialog = null
                },
            )
        }

        SettingsDialog.KEEP_PROVIDER_OFF_CONFIRM -> {
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(stringResource(R.string.settings_keep_provider_messages_off_title)) },
                text = { Text(stringResource(R.string.settings_keep_provider_messages_off_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.setKeepProviderMessages(false)
                            dialog = null
                        },
                    ) { Text(stringResource(R.string.settings_keep_provider_messages_off_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.action_cancel)) }
                },
            )
        }

        SettingsDialog.SORT_CONFIRM -> {
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(stringResource(R.string.settings_sort_again)) },
                text = { Text(stringResource(R.string.settings_sort_confirm)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.sortInboxAgain()
                            dialog = null
                        },
                    ) { Text(stringResource(R.string.settings_sort_go)) }
                },
                dismissButton = {
                    TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.action_cancel)) }
                },
            )
        }

        else -> {
            Unit
        }
    }
}

/**
 * One dialog for everything the user blocks - senders and keywords live as
 * two sections of the SAME "Block & allow list" surface rather than a new
 * settings row, because they are one mental task ("stop these messages")
 * and splitting them would leave two half-empty screens.
 */
@Composable
private fun BlockListDialog(
    blocked: List<String>,
    blockedKeywords: List<String>,
    senderSuggestions: List<ContactSuggestion>,
    onSenderQueryChange: (String) -> Unit,
    onClearSenderSuggestions: () -> Unit,
    onBlock: (String) -> Unit,
    onUnblock: (String) -> Unit,
    onAddKeyword: (String) -> Unit,
    onRemoveKeyword: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newSender by rememberSaveable { mutableStateOf("") }
    var newKeyword by rememberSaveable { mutableStateOf("") }
    var keywordError by rememberSaveable { mutableStateOf<BlockedKeywords.ValidationError?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_block_list)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.settings_blocked_senders_header),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.settings_blocked_senders_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newSender,
                        onValueChange = {
                            newSender = it
                            onSenderQueryChange(it)
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.settings_block_add_hint)) },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            if (newSender.isNotBlank()) {
                                onBlock(newSender.trim())
                                newSender = ""
                                onClearSenderSuggestions()
                            }
                        },
                    ) { Text(stringResource(R.string.settings_block_add)) }
                }
                // Contact autocomplete, same source and debounce as the compose
                // screen. Plain rows (not a LazyColumn): this dialog already
                // scrolls, and nesting a scrollable inside it would break both.
                // Picking fills the field with the NUMBER - blocking keys on the
                // normalized sender, and a display name is not blockable - while
                // the explicit Block press stays the confirmation.
                senderSuggestions.forEach { suggestion ->
                    ListItem(
                        modifier =
                            Modifier.clickable {
                                newSender = suggestion.number
                                onClearSenderSuggestions()
                            },
                        leadingContent = {
                            SenderAvatar(
                                name = suggestion.name,
                                richAvatars = true,
                                photoUri = suggestion.photoUri,
                            )
                        },
                        headlineContent = { Text(suggestion.name) },
                        supportingContent = {
                            Text(
                                text = suggestion.number,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                blocked.forEach { sender ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = sender, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onUnblock(sender) }) {
                            Text(stringResource(R.string.settings_unblock))
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.settings_blocked_keywords_header),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    text = stringResource(R.string.settings_blocked_keywords_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newKeyword,
                        onValueChange = {
                            newKeyword = it
                            keywordError = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.settings_block_keyword_hint)) },
                        singleLine = true,
                        isError = keywordError != null,
                    )
                    TextButton(
                        onClick = {
                            val error = BlockedKeywords.validate(newKeyword, blockedKeywords.toSet())
                            keywordError = error
                            if (error == null) {
                                onAddKeyword(newKeyword.trim())
                                newKeyword = ""
                            }
                        },
                    ) { Text(stringResource(R.string.settings_block_add)) }
                }
                keywordError?.let { error ->
                    Text(
                        text =
                            stringResource(
                                when (error) {
                                    BlockedKeywords.ValidationError.TOO_SHORT -> {
                                        R.string.settings_block_keyword_too_short
                                    }

                                    BlockedKeywords.ValidationError.DUPLICATE -> {
                                        R.string.settings_block_keyword_duplicate
                                    }

                                    BlockedKeywords.ValidationError.LIMIT_REACHED -> {
                                        R.string.settings_block_keyword_limit
                                    }
                                },
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                blockedKeywords.forEach { keyword ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = keyword, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onRemoveKeyword(keyword) }) {
                            Text(stringResource(R.string.settings_block_keyword_remove))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) }
        },
    )
}

/**
 * The muted-senders manager: the blocked-senders section of [BlockListDialog]
 * with "mute" in place of "block" - same field, same contact autocomplete,
 * same one-tap removal - so a user who knows one knows the other. The note
 * states exactly what a mute covers (OTPs quiet, scam warnings kept), so
 * the decision is discoverable where the list is managed.
 */
@Composable
private fun MutedSendersDialog(
    muted: List<String>,
    senderSuggestions: List<ContactSuggestion>,
    onSenderQueryChange: (String) -> Unit,
    onClearSenderSuggestions: () -> Unit,
    onMute: (String) -> Unit,
    onUnmute: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newSender by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_muted_senders)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.settings_muted_senders_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newSender,
                        onValueChange = {
                            newSender = it
                            onSenderQueryChange(it)
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.settings_block_add_hint)) },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            if (newSender.isNotBlank()) {
                                onMute(newSender.trim())
                                newSender = ""
                                onClearSenderSuggestions()
                            }
                        },
                    ) { Text(stringResource(R.string.settings_mute_add)) }
                }
                // Same contact autocomplete as the block dialog; picking fills
                // the NUMBER (muting keys on the normalized sender).
                senderSuggestions.forEach { suggestion ->
                    ListItem(
                        modifier =
                            Modifier.clickable {
                                newSender = suggestion.number
                                onClearSenderSuggestions()
                            },
                        leadingContent = {
                            SenderAvatar(
                                name = suggestion.name,
                                richAvatars = true,
                                photoUri = suggestion.photoUri,
                            )
                        },
                        headlineContent = { Text(suggestion.name) },
                        supportingContent = {
                            Text(
                                text = suggestion.number,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                if (muted.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_muted_senders_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                muted.forEach { sender ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = sender, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onUnmute(sender) }) {
                            Text(stringResource(R.string.settings_unmute))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) }
        },
    )
}

@Composable
private fun messageSortOrderLabel(order: MessageSortOrder): String =
    when (order) {
        MessageSortOrder.RECEIVED -> stringResource(R.string.settings_message_sort_received)
        MessageSortOrder.SENT -> stringResource(R.string.settings_message_sort_sent)
    }

/**
 * The user-facing name of a selection-bar action - the SAME strings the bar
 * itself uses (its tooltips and menu entries), so the Settings list and
 * the bar can never disagree about what an action is called.
 */
@StringRes
fun MessageSelectionAction.labelRes(): Int =
    when (this) {
        MessageSelectionAction.COPY -> R.string.action_copy_message
        MessageSelectionAction.DELETE -> R.string.ui_action_delete
        MessageSelectionAction.MORE_DETAILS -> R.string.action_message_details
        MessageSelectionAction.FORWARD -> R.string.action_forward_message
        MessageSelectionAction.SHARE -> R.string.action_share_message
        MessageSelectionAction.SELECT_ALL -> R.string.action_select_all
        MessageSelectionAction.COPY_OTP -> R.string.action_copy_otp
        MessageSelectionAction.ADD_RULE -> R.string.action_add_rule
        MessageSelectionAction.SAVE_ATTACHMENT -> R.string.action_save_attachment
    }

/** Row summary: the actions that sit in the bar, in order ("Copy message, Delete, More details"). */
@Composable
private fun selectionActionOrderSummary(ordered: List<MessageSelectionAction>): String {
    val inline = ordered.take(ConversationSelectionBarLayout.INLINE_SLOTS).map { stringResource(it.labelRes()) }
    return inline.joinToString(", ")
}

@Composable
private fun delayedSendDelayLabel(delay: DelayedSendDelay): String = stringResource(R.string.settings_delayed_send_seconds, delay.seconds)

@Composable
internal fun binRetentionLabel(retention: BinRetention): String =
    when (retention) {
        BinRetention.DAYS_7 -> stringResource(R.string.settings_bin_retention_7)
        BinRetention.DAYS_30 -> stringResource(R.string.settings_bin_retention_30)
        BinRetention.DAYS_90 -> stringResource(R.string.settings_bin_retention_90)
        BinRetention.FOREVER -> stringResource(R.string.settings_bin_retention_forever)
    }
