package app.jubudu.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.domain.model.HighlightSpans
import app.jubudu.domain.model.ListDensity
import app.jubudu.domain.model.RowTimeStyle
import app.jubudu.domain.model.ViewOptions
import app.jubudu.ui.common.RelativeTime
import app.jubudu.ui.common.rememberRelativeTimeStrings

/** The user's list and conversation view options (F21), provided at the app root. */
val LocalViewOptions = staticCompositionLocalOf { ViewOptions() }

/** [body] with [HighlightSpans] ranges in bold; plain when [enabled] is false. */
fun highlighted(
    body: String,
    code: String?,
    enabled: Boolean,
): AnnotatedString {
    val ranges = if (enabled) HighlightSpans.find(body, code) else emptyList()
    return buildAnnotatedString {
        append(body)
        for (r in ranges) addStyle(SpanStyle(fontWeight = FontWeight.Bold), r.first, r.last + 1)
    }
}

/** Dialog with a live preview and every F21 control. Message text size stays in its own row. */
@Composable
fun ViewOptionsDialog(
    options: ViewOptions,
    textSizeLabel: String,
    onChange: (ViewOptions) -> Unit,
    onOpenTextSize: () -> Unit,
    onDismiss: () -> Unit,
) {
    val style = options.rowStyle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_view_options)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.view_options_done)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (style.showAvatar) {
                                SenderAvatar(
                                    name = stringResource(R.string.view_options_sample_sender),
                                    size = style.avatarSizeDp.dp,
                                )
                            }
                            Column(Modifier.weight(1f).padding(start = if (style.showAvatar) 8.dp else 0.dp)) {
                                Text(
                                    stringResource(R.string.view_options_sample_sender),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    highlighted(stringResource(R.string.view_options_sample_preview), "482913", style.highlight),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = style.previewMaxLines,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(if (style.clockTime) "14:05" else "Today", style = MaterialTheme.typography.labelMedium)
                        }
                        Text(
                            highlighted(stringResource(R.string.view_options_sample_in), "482913", style.highlight),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            highlighted(stringResource(R.string.view_options_sample_out), null, style.highlight),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.align(Alignment.End),
                        )
                    }
                }
                Text(stringResource(R.string.view_options_density), style = MaterialTheme.typography.labelLarge)
                Choice(stringResource(R.string.view_options_density_comfortable), options.density == ListDensity.COMFORTABLE) {
                    onChange(options.copy(density = ListDensity.COMFORTABLE))
                }
                Choice(stringResource(R.string.view_options_density_compact), options.density == ListDensity.COMPACT) {
                    onChange(options.copy(density = ListDensity.COMPACT))
                }
                if (options.density == ListDensity.COMFORTABLE) {
                    Text(stringResource(R.string.view_options_preview_lines), style = MaterialTheme.typography.labelLarge)
                    Row {
                        for (n in 1..2) Choice(n.toString(), options.previewLines == n) { onChange(options.copy(previewLines = n)) }
                    }
                }
                Toggle(stringResource(R.string.view_options_show_avatars), options.showAvatars) { onChange(options.copy(showAvatars = it)) }
                Toggle(stringResource(R.string.view_options_show_category_tag), options.showCategoryTag) {
                    onChange(options.copy(showCategoryTag = it))
                }
                Toggle(stringResource(R.string.view_options_highlight), options.highlight) { onChange(options.copy(highlight = it)) }
                Text(stringResource(R.string.view_options_time), style = MaterialTheme.typography.labelLarge)
                Choice(stringResource(R.string.view_options_time_relative), options.timeStyle == RowTimeStyle.RELATIVE) {
                    onChange(options.copy(timeStyle = RowTimeStyle.RELATIVE))
                }
                Choice(stringResource(R.string.view_options_time_clock), options.timeStyle == RowTimeStyle.CLOCK) {
                    onChange(options.copy(timeStyle = RowTimeStyle.CLOCK))
                }
                TextButton(onClick = onOpenTextSize) {
                    Text(stringResource(R.string.view_options_text_size_link, textSizeLabel))
                }
            }
        },
    )
}

@Composable
private fun Choice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(end = 8.dp).size(24.dp))
        Text(label)
    }
}

@Composable
private fun Toggle(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** The time text of a list row: the relative label, or with "Clock time" the clock (today) or a date (older). */
@Composable
fun rowTimeText(
    timestampMs: Long,
    relativeLabel: String,
): String {
    val clock = LocalViewOptions.current.rowStyle().clockTime
    val strings = rememberRelativeTimeStrings()
    return if (clock) {
        remember(timestampMs, strings) { RelativeTime.clockOrDate(timestampMs, strings) }
    } else {
        relativeLabel
    }
}
