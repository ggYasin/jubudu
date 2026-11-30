package app.jubudu.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.ui.common.HighlightTiming
import app.jubudu.ui.composemsg.ContactSuggestion
import app.jubudu.ui.navigation.PillConfig
import kotlinx.coroutines.delay

/**
 * Everything the per-section row and dialog builders need: the UI state, the
 * ViewModel, the navigation and launcher callbacks the shell wires, and the
 * open-dialog slot. One bundle so each section file is a plain extension
 * function on it instead of a branch of one giant `when`.
 */
internal class SettingsContext(
    val state: SettingsUiState,
    val viewModel: SettingsViewModel,
    val senderSuggestions: List<ContactSuggestion>,
    private val dialogState: MutableState<SettingsDialog?>,
    val onBackupNow: () -> Unit,
    val onRestore: () -> Unit,
    val onBackupSettings: () -> Unit,
    val onRestoreSettings: () -> Unit,
    val onPickBackupLocation: () -> Unit,
    val onManageRules: () -> Unit,
    val onArchived: () -> Unit,
    val onRecycleBin: () -> Unit,
    val onEditCategories: () -> Unit,
    val onPermissions: () -> Unit,
    val onPrivacyPolicy: () -> Unit,
    val onLicenses: () -> Unit,
    val onShareLogs: () -> Unit,
    val onOpenLink: (String) -> Unit,
    val onSystemNotificationSettings: () -> Unit,
    val onDirectCall: (Boolean) -> Unit,
) {
    var dialog: SettingsDialog?
        get() = dialogState.value
        set(value) {
            dialogState.value = value
        }

    val openDialog: (SettingsDialog) -> Unit = { dialog = it }
    val setDirectCall: (Boolean) -> Unit get() = onDirectCall

    // Both helpers forward the surface's leading icon, so a direct-entry
    // row (Default screen, Manage rules, Signature) shows its section icon
    // on the root screen and stays plain in the search results.
    fun row(
        section: SettingsSection,
        title: String,
        summary: String,
        onClick: () -> Unit,
    ) = rowEnabled(section, title, summary, enabled = true, onClick = onClick)

    /** Like [row], but dimmed and unclickable while [enabled] is false (its value stays stored). */
    fun rowEnabled(
        section: SettingsSection,
        title: String,
        summary: String,
        enabled: Boolean,
        onClick: () -> Unit,
    ) = SettingsRowEntry(section, title, summary) { leadingIcon ->
        SettingRow(title = title, subtitle = summary, onClick = onClick, leadingIcon = leadingIcon, enabled = enabled)
    }

    fun toggle(
        section: SettingsSection,
        title: String,
        summary: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit,
    ) = SettingsRowEntry(section, title, summary) { leadingIcon ->
        ToggleRow(title = title, subtitle = summary, checked = checked, onToggle = onToggle, leadingIcon = leadingIcon)
    }
}

/**
 * The scrolling list both settings screens render: the rows in catalog
 * order, an optional section header whenever the section changes (search
 * results keep them for context; a sub-screen's title bar already names
 * its section), and the arrival highlight - the first row satisfying
 * [isHighlightTarget] is scrolled to and flashed once, keyed on
 * [highlightKey] so a new target re-arms it and a recomposition does not.
 */
@Composable
internal fun SettingsRowList(
    rows: List<SettingsRowEntry>,
    busy: Boolean,
    showHeaders: Boolean,
    /**
     * The decorative leading icon to render for a row, or null for none. The
     * root screen answers with the section's catalog icon; a sub-screen and
     * the search results answer null. One place decides, so no row can
     * differ from its neighbours by accident.
     */
    leadingIcon: (SettingsRowEntry) -> ImageVector?,
    isHighlightTarget: (SettingsRowEntry) -> Boolean,
    highlightKey: Any?,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    // The flash fades once, then never returns for this visit - a wash that
    // reappeared on every recomposition would be a strobe.
    var highlighted by remember(highlightKey) { mutableStateOf(highlightKey != null) }
    var highlightOffset by remember(highlightKey) { mutableStateOf<Int?>(null) }
    LaunchedEffect(highlightKey, highlightOffset) {
        val offset = highlightOffset ?: return@LaunchedEffect
        // Leave the row a little clear of the top bar rather than pinning it
        // flush, so its section header stays visible for context.
        scrollState.animateScrollTo((offset - 200).coerceAtLeast(0))
        delay(HighlightTiming.HOLD_MS)
        highlighted = false
    }
    Column(modifier = modifier.verticalScroll(scrollState)) {
        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        var lastSection: SettingsSection? = null
        rows.forEach { row ->
            if (showHeaders && row.section != lastSection) {
                lastSection = row.section
                SectionHeader(stringResource(row.section.titleRes))
            }
            val icon = leadingIcon(row)
            if (isHighlightTarget(row)) {
                HighlightedRow(
                    active = highlighted,
                    onPositioned = { y -> if (highlightOffset == null) highlightOffset = y },
                    content = { row.content(icon) },
                )
            } else {
                row.content(icon)
            }
        }
    }
}

/**
 * The full settings list as a declarative model: one entry per row, with
 * the resolved title/summary the search filters on. Section order and row
 * order come from [SettingsItem]'s declaration order (see SettingsCatalog),
 * so a plain unit test can assert the exact layout; this function only maps
 * each item to its behaviour.
 */
@Composable
internal fun SettingsContext.settingsRowEntries(): List<SettingsRowEntry> {
    // A disabled section contributes only its "Show … tab" toggle (the
    // other rows configure a screen that is currently hidden), and the
    // sending-delay picker only appears while delayed sending is on.
    val visibility = SettingsVisibility(state.sections, state.delayedSendEnabled, state.codeArrivalMode == CodeArrivalMode.POPUP)
    return visibleSettingsItems(visibility).map { item ->
        val section = item.section
        val title = stringResource(item.titleRes)
        // Every row is tagged with the catalog entry it renders, so a highlight
        // can target one without each branch having to remember to say so.
        val entry =
            when (section) {
                SettingsSection.MESSAGES -> {
                    messagesRow(item, section, title)
                }

                SettingsSection.APPEARANCE -> {
                    appearanceRow(item, section, title)
                }

                SettingsSection.NOTIFICATIONS -> {
                    notificationsRow(item, section, title)
                }

                SettingsSection.OTP -> {
                    otpRow(item, section, title)
                }

                SettingsSection.INBOX -> {
                    inboxRow(item, section, title)
                }

                SettingsSection.FINANCE -> {
                    financeRow(item, section, title)
                }

                SettingsSection.ALERTS -> {
                    alertsRow(item, section, title)
                }

                SettingsSection.STARTUP -> {
                    startupRow(item, section, title)
                }

                SettingsSection.BACKUP -> {
                    backupRow(item, section, title)
                }

                SettingsSection.RULES -> {
                    rulesRow(item, section, title)
                }

                SettingsSection.SIGNATURE -> {
                    signatureRow(item, section, title)
                }

                SettingsSection.SUPPORT -> {
                    supportRow(item, section, title)
                }

                SettingsSection.ABOUT -> {
                    aboutRow(item, section, title)
                }
            }
        SettingsRowEntry(entry.section, entry.title, entry.summary, item, content = entry.content)
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

/**
 * A row that runs a one-shot action rather than editing a preference - the
 * leading icon separates it visually from the plain [SettingRow]s around it.
 */
@Composable
internal fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { DecorativeRowIcon(icon) },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

/**
 * A plain navigation/picker row. [leadingIcon], when given, is DECORATIVE:
 * it sits beside the label that already names the row, so it is rendered
 * with a null content description and TalkBack reads the row once. Tinted
 * with the theme's primary like the app's other row icons, so it follows
 * light/dark and dynamic colour; ListItem keeps its own min height, so a
 * row with an icon is as tall as one without and text still wraps freely
 * at large font scales.
 */
@Composable
internal fun SettingRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    /** Sub-screen entries list the rows they hold: one ellipsised line, not a paragraph. */
    singleLineSubtitle: Boolean = false,
    leadingIcon: ImageVector? = null,
    /** False draws the row dimmed and ignores taps; its stored value is untouched. */
    enabled: Boolean = true,
) {
    ListItem(
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.38f),
        leadingContent = leadingIcon?.let { { DecorativeRowIcon(it) } },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (singleLineSubtitle) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/**
 * The one way a settings row draws a leading glyph: no content description
 * (the row's headline is the accessible name; announcing the icon too would
 * read the row twice) and the primary tint every row icon in Settings uses.
 */
@Composable
private fun DecorativeRowIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    leadingIcon: ImageVector? = null,
) {
    ListItem(
        modifier = Modifier.clickable { onToggle(!checked) },
        leadingContent = leadingIcon?.let { { DecorativeRowIcon(it) } },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = { Switch(checked = checked, onCheckedChange = onToggle) },
    )
}

/**
 * Row that both navigates (tap anywhere) and carries a trailing switch -
 * the Recycle bin row opens the bin like Archived while its switch flips
 * the delete behaviour.
 */
@Composable
internal fun NavigableToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    icon: ImageVector? = null,
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = icon?.let { { DecorativeRowIcon(it) } },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = { Switch(checked = checked, onCheckedChange = onToggle) },
    )
}

@Composable
internal fun <T> RadioDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // Scrollable: the currency picker lists a few dozen options.
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (note != null) {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                options.forEach { (value, label) ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = selected == value,
                                    onClick = { onSelect(value) },
                                    role = Role.RadioButton,
                                ).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == value, onClick = null)
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Text(label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * A settings row the screen arrived pointed at: reports its position so the
 * list can scroll to it, and carries the same primary-color wash a message
 * highlighted from search does, fading out after [HighlightTiming.HOLD_MS].
 */
@Composable
private fun HighlightedRow(
    active: Boolean,
    onPositioned: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val wash by animateColorAsState(
        targetValue =
            if (active) {
                MaterialTheme.colorScheme.primary.copy(alpha = HighlightTiming.WASH_ALPHA)
            } else {
                Color.Transparent
            },
        animationSpec = tween(durationMillis = HighlightTiming.FADE_MS),
        label = "settings_highlight",
    )
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                // Drawn OVER the row, not behind it: a settings row is a
                // Material ListItem, which paints its own opaque surface and
                // would swallow a background tint. (The message bubbles get
                // away with a background because a bubble is narrower than its
                // row, so the wash shows around it.) At this alpha the row's
                // text stays legible through the wash.
                .drawWithContent {
                    drawContent()
                    drawRect(wash)
                }.onGloballyPositioned { onPositioned(it.positionInParent().y.toInt()) },
    ) {
        content()
    }
}

/** "All 6 shown" / "4 of 6 shown" / "None - the pill row is hidden" - one summary for every screen's pills. */
@Composable
internal fun <T> visiblePillsSummary(pills: PillConfig<T>): String {
    val total = pills.ordered.size
    return when (val shown = pills.visible.size) {
        total -> stringResource(R.string.settings_inbox_visible_pills_summary_all, total)
        0 -> stringResource(R.string.settings_inbox_visible_pills_summary_none)
        else -> stringResource(R.string.settings_inbox_visible_pills_summary_some, shown, total)
    }
}
