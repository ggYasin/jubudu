package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.domain.model.StartDestination
import app.jubudu.ui.alerts.displayName
import app.jubudu.ui.components.displayName
import app.jubudu.ui.finance.displayName

/** Rows of the Alerts section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.alertsRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.SHOW_ALERTS_TAB -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.sections.alerts) {
                            R.string.settings_show_tab_on
                        } else {
                            R.string.settings_show_alerts_tab_off
                        },
                    ),
                checked = state.sections.alerts,
                onToggle = { viewModel.setSectionEnabled(StartDestination.ALERTS, it) },
            )
        }

        SettingsItem.ALERTS_PILL_ORDER -> {
            row(section, title, stringResource(R.string.settings_pill_order_summary)) {
                openDialog(SettingsDialog.ALERTS_PILL_ORDER)
            }
        }

        SettingsItem.ALERTS_VISIBLE_PILLS -> {
            val pills by viewModel.alertsPills.collectAsStateWithLifecycle()
            row(section, title, visiblePillsSummary(pills)) {
                openDialog(SettingsDialog.ALERTS_VISIBLE_PILLS)
            }
        }

        else -> {
            error("Not a Alerts row: $item")
        }
    }

/** Dialogs opened from the Alerts section's rows. */
@Composable
internal fun SettingsContext.alertsDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.ALERTS_VISIBLE_PILLS -> {
            val pills by viewModel.alertsPills.collectAsStateWithLifecycle()
            VisiblePillsDialog(
                pills = pills,
                hint = stringResource(R.string.settings_alerts_visible_pills_hint),
                label = { it.displayName() },
                onConfirm = {
                    viewModel.setAlertsHiddenPills(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.ALERTS_PILL_ORDER -> {
            val pills by viewModel.alertsPills.collectAsStateWithLifecycle()
            PillOrderDialog(
                title = stringResource(R.string.settings_pill_order),
                order = pills.ordered,
                label = { it.displayName() },
                onOrderChange = viewModel::setAlertsPillOrder,
                onReset = {
                    viewModel.resetAlertsPillOrder()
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
