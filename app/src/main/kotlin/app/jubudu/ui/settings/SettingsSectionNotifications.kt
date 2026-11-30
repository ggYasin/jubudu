package app.jubudu.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CategoryBehaviour
import app.jubudu.domain.model.CategoryBehaviours
import app.jubudu.domain.model.CategoryNotify
import app.jubudu.domain.model.NotificationAction

/** Rows of the Notifications section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.notificationsRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        // TODO: deliveryReports is written here but not consumed yet - the
        //  platform stage must read it in SmsSender to request delivery
        //  status for outgoing messages.
        SettingsItem.DELIVERY_REPORTS -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_delivery_reports_summary),
                checked = state.deliveryReports,
                onToggle = viewModel::setDeliveryReports,
            )
        }

        SettingsItem.NOTIFICATION_ACTIONS -> {
            row(section, title, notificationActionsSummary(state.notificationActions)) {
                openDialog(SettingsDialog.NOTIFICATION_ACTIONS)
            }
        }

        SettingsItem.CATEGORY_BEHAVIOUR -> {
            row(section, title, stringResource(R.string.settings_category_behaviour_summary)) {
                openDialog(SettingsDialog.CATEGORY_BEHAVIOUR)
            }
        }

        SettingsItem.TRANSACTION_NOTIFICATIONS -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_transaction_notifications_summary),
                checked = state.transactionNotifications,
                onToggle = viewModel::setTransactionNotifications,
            )
        }

        // ACTION row (leading icon per convention): leaves the app for
        // Android's own notification settings, where per-category
        // channels are tuned. Nothing is stored, nothing to back up.
        SettingsItem.SYSTEM_NOTIFICATION_SETTINGS -> {
            val systemSummary = stringResource(R.string.settings_system_notifications_summary)
            SettingsRowEntry(section, title, systemSummary) {
                ActionRow(
                    icon = Icons.AutoMirrored.Outlined.OpenInNew,
                    title = title,
                    subtitle = systemSummary,
                    onClick = onSystemNotificationSettings,
                )
            }
        }

        else -> {
            error("Not a Notifications row: $item")
        }
    }

/** Dialogs opened from the Notifications section's rows. */
@Composable
internal fun SettingsContext.notificationsDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.NOTIFICATION_ACTIONS -> {
            NotificationActionsDialog(
                selected = state.notificationActions,
                directCall = state.directCall,
                onDirectCall = setDirectCall,
                onConfirm = {
                    viewModel.setNotificationActions(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.CATEGORY_BEHAVIOUR -> {
            val behaviours by viewModel.categoryBehaviours.collectAsState()
            CategoryBehaviourDialog(
                behaviours = behaviours,
                onChange = viewModel::setCategoryBehaviour,
                onDismiss = { dialog = null },
            )
        }

        else -> {
            Unit
        }
    }
}

/** One row per category: its notification (on / silent / off, tap to cycle) and whether it is marked read on arrival. */
@Composable
private fun CategoryBehaviourDialog(
    behaviours: Map<Category, CategoryBehaviour>,
    onChange: (Category, CategoryBehaviour) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_category_behaviour)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_category_behaviour_hint), style = MaterialTheme.typography.bodySmall)
                for (category in CategoryBehaviours.CONFIGURABLE) {
                    val b = CategoryBehaviours.of(behaviours, category)
                    Text(
                        categoryLabel(category),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                val next = CategoryNotify.entries[(b.notify.ordinal + 1) % CategoryNotify.entries.size]
                                onChange(category, b.copy(notify = next))
                            },
                        ) { Text(notifyLabel(b.notify)) }
                        Spacer(Modifier.weight(1f))
                        Row(
                            modifier =
                                Modifier.toggleable(
                                    value = b.markRead,
                                    role = Role.Checkbox,
                                    onValueChange = { onChange(category, b.copy(markRead = it)) },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = b.markRead, onCheckedChange = null)
                            Text(stringResource(R.string.settings_category_mark_read), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun notifyLabel(notify: CategoryNotify): String =
    stringResource(
        when (notify) {
            CategoryNotify.ON -> R.string.settings_category_notify_on
            CategoryNotify.SILENT -> R.string.settings_category_notify_silent
            CategoryNotify.OFF -> R.string.settings_category_notify_off
        },
    )

@Composable
private fun categoryLabel(category: Category): String =
    stringResource(
        when (category) {
            Category.SPAM -> R.string.settings_category_spam
            Category.PROMOTIONAL -> R.string.settings_category_promotional
            Category.UNKNOWN -> R.string.settings_category_unknown
            Category.IMPORTANT -> R.string.settings_category_important
            else -> R.string.settings_category_personal
        },
    )

/**
 * Multi-select picker for notification action buttons. Android renders at
 * most 3 actions on a notification, so selection is capped at [MAX_NOTIFICATION_ACTIONS].
 */
@Composable
private fun NotificationActionsDialog(
    selected: Set<NotificationAction>,
    /**
     * The Direct call preference, surfaced under the Call entry as a NESTED
     * control (not a second catalog row - SettingsCatalogTest pins that
     * every row lives on one screen). It writes the same preference as the
     * Messages row and commits immediately, independent of Save/Cancel,
     * because switching it on may need the CALL_PHONE request.
     */
    directCall: Boolean,
    onDirectCall: (Boolean) -> Unit,
    onConfirm: (Set<NotificationAction>) -> Unit,
    onDismiss: () -> Unit,
) {
    var current by remember { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_notification_actions)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.settings_notification_actions_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                NotificationAction.entries.forEach { action ->
                    val checked = action in current
                    val enabled = checked || current.size < MAX_NOTIFICATION_ACTIONS
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = checked,
                                    enabled = enabled,
                                    onValueChange = {
                                        current = if (it) current + action else current - action
                                    },
                                    role = Role.Checkbox,
                                ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Text(notificationActionLabel(action))
                    }
                    if (action == NotificationAction.CALL && checked) {
                        DirectCallNestedSwitch(checked = directCall, onToggle = onDirectCall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(current) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

private const val MAX_NOTIFICATION_ACTIONS = 3

/**
 * The Direct call switch as it appears INSIDE the notification-action
 * picker, indented under a checked Call entry: the same preference as
 * Settings → Messages → Direct call (one stored value, one catalog row),
 * with the short summary that names the consequence - the call is placed
 * at once, no confirmation.
 */
@Composable
private fun DirectCallNestedSwitch(
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 36.dp)
                .heightIn(min = 48.dp)
                .toggleable(value = checked, onValueChange = onToggle, role = Role.Switch)
                .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_direct_call), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = stringResource(R.string.settings_direct_call_short_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun notificationActionLabel(action: NotificationAction): String =
    when (action) {
        NotificationAction.MARK_READ -> stringResource(R.string.action_mark_read)
        NotificationAction.DELETE -> stringResource(R.string.ui_action_delete)
        NotificationAction.REPLY -> stringResource(R.string.notification_action_reply)
        NotificationAction.CALL -> stringResource(R.string.notification_action_call)
        NotificationAction.SHARE -> stringResource(R.string.notification_action_share)
        NotificationAction.COPY_OTP -> stringResource(R.string.action_copy_otp)
        NotificationAction.SHARE_OTP -> stringResource(R.string.notification_action_share_otp)
    }

@Composable
private fun notificationActionsSummary(actions: Set<NotificationAction>): String =
    if (actions.isEmpty()) {
        stringResource(R.string.settings_notification_actions_none)
    } else {
        NotificationAction.entries
            .filter { it in actions }
            .map { notificationActionLabel(it) }
            .joinToString(separator = ", ")
    }
