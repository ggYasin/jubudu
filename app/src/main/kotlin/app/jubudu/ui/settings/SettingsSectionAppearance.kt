package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.jubudu.R
import app.jubudu.domain.model.LogoBackground
import app.jubudu.domain.model.MessageTextSize
import app.jubudu.domain.model.ThemeMode
import app.jubudu.domain.model.TimeFormat

/** Rows of the Appearance section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.appearanceRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.THEME -> {
            row(section, title, themeLabel(state.theme)) { openDialog(SettingsDialog.THEME) }
        }

        SettingsItem.DYNAMIC_COLOR -> {
            toggle(
                section = section,
                title = title,
                summary = stringResource(R.string.settings_dynamic_color_summary),
                checked = state.dynamicColor,
                onToggle = viewModel::setDynamicColor,
            )
        }

        SettingsItem.SHOW_RICH_AVATARS -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.showRichAvatars) {
                            R.string.settings_show_rich_avatars_on
                        } else {
                            R.string.settings_show_rich_avatars_off
                        },
                    ),
                checked = state.showRichAvatars,
                onToggle = viewModel::setShowRichAvatars,
            )
        }

        SettingsItem.LOGO_BACKGROUND -> {
            row(section, title, logoBackgroundLabel(state.logoBackground)) {
                openDialog(SettingsDialog.LOGO_BACKGROUND)
            }
        }

        // GitHub #157. The summary says plainly that Android's own
        // font-size setting already applies: this multiplies it.
        SettingsItem.MESSAGE_TEXT_SIZE -> {
            row(
                section,
                title,
                stringResource(R.string.settings_message_text_size_summary, messageTextSizeLabel(state.messageTextSize)),
            ) {
                openDialog(SettingsDialog.MESSAGE_TEXT_SIZE)
            }
        }

        // GitHub #158.
        SettingsItem.TIME_FORMAT -> {
            row(section, title, timeFormatLabel(state.timeFormat)) {
                openDialog(SettingsDialog.TIME_FORMAT)
            }
        }

        else -> {
            error("Not a Appearance row: $item")
        }
    }

/** Dialogs opened from the Appearance section's rows. */
@Composable
internal fun SettingsContext.appearanceDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.THEME -> {
            RadioDialog(
                title = stringResource(R.string.settings_theme),
                options = ThemeMode.entries.map { it to themeLabel(it) },
                selected = state.theme,
                onSelect = {
                    viewModel.setTheme(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.LOGO_BACKGROUND -> {
            RadioDialog(
                title = stringResource(R.string.settings_logo_background),
                options = LogoBackground.entries.map { it to logoBackgroundLabel(it) },
                selected = state.logoBackground,
                onSelect = {
                    viewModel.setLogoBackground(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.MESSAGE_TEXT_SIZE -> {
            RadioDialog(
                title = stringResource(R.string.settings_message_text_size),
                options = MessageTextSize.entries.map { it to messageTextSizeLabel(it) },
                selected = state.messageTextSize,
                onSelect = {
                    viewModel.setMessageTextSize(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.TIME_FORMAT -> {
            RadioDialog(
                title = stringResource(R.string.settings_time_format),
                options = TimeFormat.entries.map { it to timeFormatLabel(it) },
                selected = state.timeFormat,
                onSelect = {
                    viewModel.setTimeFormat(it)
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
private fun logoBackgroundLabel(value: LogoBackground): String =
    stringResource(
        when (value) {
            LogoBackground.WHITE -> R.string.logo_background_white
            LogoBackground.DARK -> R.string.logo_background_dark
            LogoBackground.DYNAMIC -> R.string.logo_background_dynamic
            LogoBackground.NONE -> R.string.logo_background_none
        },
    )

@Composable
private fun messageTextSizeLabel(value: MessageTextSize): String =
    stringResource(
        when (value) {
            MessageTextSize.SMALL -> R.string.message_text_size_small
            MessageTextSize.DEFAULT -> R.string.message_text_size_default
            MessageTextSize.LARGE -> R.string.message_text_size_large
            MessageTextSize.EXTRA_LARGE -> R.string.message_text_size_extra_large
        },
    )

@Composable
private fun timeFormatLabel(value: TimeFormat): String =
    stringResource(
        when (value) {
            TimeFormat.SYSTEM -> R.string.time_format_system
            TimeFormat.HOUR_12 -> R.string.time_format_12_hour
            TimeFormat.HOUR_24 -> R.string.time_format_24_hour
        },
    )

@Composable
private fun themeLabel(mode: ThemeMode): String =
    when (mode) {
        ThemeMode.SYSTEM -> stringResource(R.string.theme_system)
        ThemeMode.LIGHT -> stringResource(R.string.theme_light)
        ThemeMode.DARK -> stringResource(R.string.theme_dark)
    }
