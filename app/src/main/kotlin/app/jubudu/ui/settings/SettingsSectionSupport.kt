package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.jubudu.R

/** Rows of the Support section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.supportRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.STAR_ON_GITHUB -> {
            // Deliberately the SAME resource as About's Source code
            // row: one URL, so the two can never drift apart.
            val url = stringResource(R.string.url_source_code)
            row(section, title, stringResource(R.string.settings_star_on_github_summary)) { onOpenLink(url) }
        }

        else -> {
            error("Not a Support row: $item")
        }
    }
