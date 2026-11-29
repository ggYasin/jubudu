package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.jubudu.R
import app.jubudu.domain.model.StartDestination

/** Rows of the Startup section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.startupRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.DEFAULT_SCREEN -> {
            // The summary shows the EFFECTIVE start screen: a stored
            // preference for a disabled section resolves to the first
            // enabled tab, exactly as navigation does at cold start.
            row(section, title, destinationLabel(state.sections.resolveStart(state.defaultDestination))) {
                openDialog(SettingsDialog.DEFAULT_SCREEN)
            }
        }

        else -> {
            error("Not a Startup row: $item")
        }
    }

/** Dialogs opened from the Startup section's rows. */
@Composable
internal fun SettingsContext.startupDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.DEFAULT_SCREEN -> {
            RadioDialog(
                title = stringResource(R.string.settings_default_screen),
                // Only enabled sections are offered - a hidden tab cannot be
                // the start screen. The stored preference survives untouched;
                // what is selected here is the EFFECTIVE start (the same
                // resolution navigation applies at cold start).
                options = state.sections.visibleTabs.map { it to destinationLabel(it) },
                selected = state.sections.resolveStart(state.defaultDestination),
                onSelect = {
                    viewModel.setDefaultDestination(it)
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
private fun destinationLabel(destination: StartDestination): String =
    when (destination) {
        StartDestination.INBOX -> stringResource(R.string.nav_inbox)
        StartDestination.FINANCE -> stringResource(R.string.nav_finance)
        StartDestination.ALERTS -> stringResource(R.string.nav_alerts)
    }
