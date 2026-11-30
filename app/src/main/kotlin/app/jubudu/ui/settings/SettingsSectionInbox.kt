package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.StartDestination
import app.jubudu.domain.model.SwipeAction
import app.jubudu.domain.model.SwipeDeadZone
import app.jubudu.ui.alerts.displayName
import app.jubudu.ui.components.defaultLabel
import app.jubudu.ui.components.displayName
import app.jubudu.ui.finance.displayName

/** Rows of the Inbox section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.inboxRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.SHOW_INBOX_TAB -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.sections.inbox) {
                            R.string.settings_show_tab_on
                        } else {
                            R.string.settings_show_inbox_tab_off
                        },
                    ),
                checked = state.sections.inbox,
                onToggle = { viewModel.setSectionEnabled(StartDestination.INBOX, it) },
            )
        }

        SettingsItem.INBOX_PILL_ORDER -> {
            row(section, title, stringResource(R.string.settings_pill_order_summary)) {
                openDialog(SettingsDialog.INBOX_PILL_ORDER)
            }
        }

        SettingsItem.INBOX_VISIBLE_PILLS -> {
            val pills by viewModel.inboxPills.collectAsStateWithLifecycle()
            row(section, title, visiblePillsSummary(pills.pills)) {
                openDialog(SettingsDialog.INBOX_VISIBLE_PILLS)
            }
        }

        SettingsItem.INBOX_CATEGORIES -> {
            row(section, title, stringResource(R.string.settings_edit_categories_summary), onEditCategories)
        }

        SettingsItem.SWIPE_BETWEEN_CATEGORIES -> {
            val on by viewModel.swipeBetweenCategories.collectAsStateWithLifecycle()
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (on) R.string.settings_swipe_between_categories_on else R.string.settings_swipe_between_categories_off,
                    ),
                checked = on,
                onToggle = viewModel::setSwipeBetweenCategories,
            )
        }

        SettingsItem.INBOX_UNREAD_TOGGLE -> {
            val shown by viewModel.inboxUnreadToggle.collectAsStateWithLifecycle()
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (shown) {
                            R.string.settings_inbox_unread_toggle_on
                        } else {
                            R.string.settings_inbox_unread_toggle_off
                        },
                    ),
                checked = shown,
                onToggle = viewModel::setInboxUnreadToggle,
            )
        }

        SettingsItem.DEFAULT_INBOX_FILTER -> {
            row(section, title, inboxFilterLabel(state.defaultInboxFilter)) {
                openDialog(SettingsDialog.DEFAULT_FILTER)
            }
        }

        SettingsItem.SWIPE_ACTIONS_ENABLED -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.swipeActionsEnabled) {
                            R.string.settings_swipe_actions_on
                        } else {
                            R.string.settings_swipe_actions_off
                        },
                    ),
                checked = state.swipeActionsEnabled,
                onToggle = viewModel::setSwipeActionsEnabled,
            )
        }

        SettingsItem.SWIPE_RIGHT -> {
            rowEnabled(section, title, swipeActionLabel(state.swipeActionStart), state.swipeActionsEnabled) {
                openDialog(SettingsDialog.SWIPE_START)
            }
        }

        SettingsItem.SWIPE_LEFT -> {
            rowEnabled(section, title, swipeActionLabel(state.swipeActionEnd), state.swipeActionsEnabled) {
                openDialog(SettingsDialog.SWIPE_END)
            }
        }

        SettingsItem.SWIPE_DEAD_ZONE -> {
            rowEnabled(section, title, swipeDeadZoneSummary(state.swipeDeadZone), state.swipeActionsEnabled) {
                openDialog(SettingsDialog.SWIPE_DEAD_ZONE)
            }
        }

        else -> {
            error("Not a Inbox row: $item")
        }
    }

/** Dialogs opened from the Inbox section's rows. */
@Composable
internal fun SettingsContext.inboxDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.INBOX_PILL_ORDER -> {
            // Hidden pills are reordered too, under their built-in names: the
            // order is one preference, visibility another (InboxPillConfig).
            val pills by viewModel.inboxPills.collectAsStateWithLifecycle()
            PillOrderDialog(
                title = stringResource(R.string.settings_pill_order),
                order = pills.ordered,
                label = { it.defaultLabel() },
                onOrderChange = viewModel::setInboxPillOrder,
                onReset = {
                    viewModel.resetInboxPillOrder()
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.INBOX_VISIBLE_PILLS -> {
            val pills by viewModel.inboxPills.collectAsStateWithLifecycle()
            VisiblePillsDialog(
                pills = pills.pills,
                hint = stringResource(R.string.settings_inbox_visible_pills_hint),
                label = { it.defaultLabel() },
                onConfirm = {
                    viewModel.setInboxHiddenPills(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.SWIPE_START -> {
            RadioDialog(
                title = stringResource(R.string.settings_swipe_right),
                options = SwipeAction.entries.map { it to swipeActionLabel(it) },
                selected = state.swipeActionStart,
                onSelect = {
                    viewModel.setSwipeActionStart(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.SWIPE_END -> {
            RadioDialog(
                title = stringResource(R.string.settings_swipe_left),
                options = SwipeAction.entries.map { it to swipeActionLabel(it) },
                selected = state.swipeActionEnd,
                onSelect = {
                    viewModel.setSwipeActionEnd(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.SWIPE_DEAD_ZONE -> {
            SwipeDeadZoneDialog(
                value = state.swipeDeadZone,
                onChange = viewModel::setSwipeDeadZone,
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.DEFAULT_FILTER -> {
            RadioDialog(
                title = stringResource(R.string.settings_default_inbox_filter),
                options =
                    (listOf<Category?>(null) + Category.entries).map { it to inboxFilterLabel(it) },
                selected = state.defaultInboxFilter,
                onSelect = {
                    viewModel.setDefaultInboxFilter(it)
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
private fun swipeDeadZoneSummary(zone: SwipeDeadZone): String =
    if (zone.enabled) {
        stringResource(R.string.settings_swipe_dead_zone_summary_on, zone.widthPercent)
    } else {
        stringResource(R.string.settings_swipe_dead_zone_summary_off)
    }

@Composable
private fun swipeActionLabel(action: SwipeAction): String =
    when (action) {
        SwipeAction.NONE -> stringResource(R.string.swipe_action_none)
        SwipeAction.TOGGLE_READ -> stringResource(R.string.swipe_action_toggle_read)
        SwipeAction.DELETE -> stringResource(R.string.ui_action_delete)
        SwipeAction.ARCHIVE -> stringResource(R.string.action_archive)
    }

@Composable
private fun inboxFilterLabel(filter: Category?): String = filter?.displayName() ?: stringResource(R.string.settings_filter_all)
