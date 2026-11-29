package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.jubudu.R

/** Rows of the Rules section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.rulesRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.MANAGE_RULES -> {
            row(section, title, stringResource(R.string.settings_manage_rules_summary), onManageRules)
        }

        else -> {
            error("Not a Rules row: $item")
        }
    }
