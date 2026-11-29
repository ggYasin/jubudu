package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.jubudu.BuildConfig
import app.jubudu.R

/** Rows of the About section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.aboutRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.VERSION -> {
            // Interpolate the real build version so the link always lands
            // on this build's release notes - never a hardcoded tag.
            val url = stringResource(R.string.url_release_notes, BuildConfig.VERSION_NAME)
            row(section, title, appVersion()) { onOpenLink(url) }
        }

        SettingsItem.SOURCE_CODE -> {
            val url = stringResource(R.string.url_source_code)
            row(section, title, stringResource(R.string.settings_source_code_summary)) { onOpenLink(url) }
        }

        SettingsItem.SHARE_LOGS -> {
            row(section, title, stringResource(R.string.settings_share_logs_summary), onShareLogs)
        }

        SettingsItem.PERMISSIONS -> {
            row(section, title, stringResource(R.string.settings_permissions_summary), onPermissions)
        }

        SettingsItem.PRIVACY_POLICY -> {
            row(section, title, stringResource(R.string.settings_privacy_policy_summary), onPrivacyPolicy)
        }

        SettingsItem.LICENSES -> {
            row(section, title, stringResource(R.string.settings_licenses_summary), onLicenses)
        }

        else -> {
            error("Not a About row: $item")
        }
    }

@Composable
private fun appVersion(): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "-"
    } catch (_: Exception) {
        "-"
    }
}
