package app.jubudu.ui.rules

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.domain.iranrules.FamilyRow
import app.jubudu.domain.iranrules.OverlayPhrases
import app.jubudu.domain.iranrules.PackOutcome
import app.jubudu.domain.iranrules.PhraseError
import app.jubudu.domain.iranrules.PhraseRow
import app.jubudu.domain.iranrules.PhraseState
import app.jubudu.ui.components.TooltipIconButton

/** Settings > Spam and codes rules > Persian rules: the families, the protect classes, the pack settings and one family's phrases. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IranRulesScreen(
    onBack: () -> Unit,
    initialFamily: String? = null,
    viewModel: IranRulesViewModel = hiltViewModel(),
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    var opened by rememberSaveable { mutableStateOf(initialFamily) }
    androidx.compose.runtime.LaunchedEffect(opened) { viewModel.open(opened) }
    val goBack = { if (opened != null) opened = null else onBack() }
    BackHandler(enabled = opened != null) { opened = null }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(opened?.let { familyLabel(it) } ?: stringResource(R.string.iran_rules_title)) },
                navigationIcon = {
                    TooltipIconButton(
                        label = stringResource(R.string.action_back),
                        onClick = goBack,
                        icon = Icons.AutoMirrored.Outlined.ArrowBack,
                    )
                },
            )
        },
    ) { padding ->
        val state = ui.state
        val detail = ui.detail
        when {
            ui.loaded && !ui.available -> {
                Text(stringResource(R.string.iran_rules_unavailable), Modifier.padding(padding).padding(16.dp))
            }

            state == null -> {
                Unit
            }

            opened != null && detail != null -> {
                val family = (state.blockFamilies + state.protectClasses).firstOrNull { it.name == opened }
                FamilyPhrases(Modifier.padding(padding), family, detail, viewModel)
            }

            opened != null -> {
                Unit
            }

            else -> {
                LazyColumn(Modifier.padding(padding)) {
                    items(state.blockFamilies, key = { "b:" + it.name }) { f -> FamilyListRow(f, viewModel) { opened = f.name } }
                    item { SectionTitle(stringResource(R.string.iran_rules_settings_section)) }
                    items(state.settings, key = { "s:" + it.key }) { s -> SettingListRow(s.key, s.value, s.options, viewModel) }
                    item {
                        SectionTitle(stringResource(R.string.iran_rules_protect_section))
                        Text(
                            stringResource(R.string.iran_rules_protect_note),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    items(state.protectClasses, key = { "p:" + it.name }) { f -> FamilyListRow(f, viewModel) { opened = f.name } }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun FamilyListRow(
    f: FamilyRow,
    viewModel: IranRulesViewModel,
    onOpen: () -> Unit,
) {
    val outcome = if (f.isProtect) null else outcomeLabel(f.outcome)
    val count = stringResource(R.string.iran_rules_phrase_count, f.phraseCount)
    val summary = listOfNotNull(strengthLabel(f.strength), outcome, count).joinToString(" · ")
    ListItem(
        modifier = Modifier.clickable(onClick = onOpen),
        headlineContent = { Text(familyLabel(f.name)) },
        supportingContent = { Text(if (f.edited) summary + " · " + stringResource(R.string.iran_rules_edited) else summary) },
        trailingContent =
            if (f.isProtect) {
                null
            } else {
                { Switch(checked = f.enabled, onCheckedChange = { viewModel.setEnabled(f.name, it) }) }
            },
    )
}

@Composable
private fun SettingListRow(
    key: String,
    value: String,
    options: List<String>,
    viewModel: IranRulesViewModel,
) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.clickable { menu = true },
        headlineContent = { Text(settingTitle(key)) },
        supportingContent = { Text(settingValueLabel(value)) },
    )
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        options.forEach { o ->
            DropdownMenuItem(text = { Text(settingValueLabel(o)) }, onClick = {
                menu = false
                viewModel.setSetting(key, o)
            })
        }
    }
}

@Composable
private fun FamilyPhrases(
    modifier: Modifier,
    family: FamilyRow?,
    detail: FamilyDetail,
    viewModel: IranRulesViewModel,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var confirmRestore by remember { mutableStateOf(false) }
    val liveError = if (draft.isBlank()) null else OverlayPhrases.validate(draft).error
    val error = liveError ?: detail.draftError
    LazyColumn(modifier) {
        if (family != null && !family.isProtect && family.allowedOutcomes.size > 1 && family.settingKey == null) {
            item { OutcomeRow(family, viewModel) }
        }
        item {
            Column(Modifier.padding(16.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(stringResource(R.string.iran_rules_new_phrase_hint)) },
                    isError = error != null || detail.rejected,
                    supportingText = {
                        PhraseFeedback(error, detail)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    OutlinedButton(onClick = { viewModel.testPhrase(draft) }, enabled = draft.isNotBlank()) {
                        Text(stringResource(R.string.iran_rules_test_phrase))
                    }
                    TextButton(
                        onClick = {
                            viewModel.addPhrase(draft)
                            if (liveError == null) draft = ""
                        },
                        enabled = draft.isNotBlank() && liveError == null,
                    ) { Text(stringResource(R.string.iran_rules_add_phrase)) }
                }
            }
        }
        items(detail.phrases, key = { it.state.name + it.id }) { p -> PhraseListRow(p, family?.isProtect == true, viewModel) }
        item {
            TextButton(onClick = { confirmRestore = true }, modifier = Modifier.padding(8.dp)) {
                Text(stringResource(R.string.iran_rules_restore_defaults))
            }
        }
    }
    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text(stringResource(R.string.iran_rules_restore_confirm_title)) },
            text = { Text(stringResource(R.string.iran_rules_restore_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = false
                    viewModel.restoreDefaults()
                }) { Text(stringResource(R.string.iran_rules_restore_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text(stringResource(R.string.iran_rules_cancel)) } },
        )
    }
}

@Composable
private fun OutcomeRow(
    family: FamilyRow,
    viewModel: IranRulesViewModel,
) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.clickable { menu = true },
        headlineContent = { Text(outcomeLabel(family.outcome)) },
    )
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        family.allowedOutcomes.forEach { o: PackOutcome ->
            DropdownMenuItem(text = { Text(outcomeLabel(o)) }, onClick = {
                menu = false
                viewModel.setOutcome(family.name, o)
            })
        }
    }
    HorizontalDivider()
}

@Composable
private fun PhraseListRow(
    p: PhraseRow,
    protect: Boolean,
    viewModel: IranRulesViewModel,
) {
    val tag =
        when (p.state) {
            PhraseState.YOURS -> stringResource(R.string.iran_rules_phrase_yours)
            PhraseState.DISABLED -> stringResource(R.string.iran_rules_phrase_disabled)
            PhraseState.SHIPPED -> null
        }
    ListItem(
        headlineContent = { Text(p.text) },
        supportingContent = tag?.let { { Text(it) } },
        trailingContent = {
            val action =
                when (p.state) {
                    PhraseState.SHIPPED -> {
                        if (protect) null else PhraseAction(R.string.iran_rules_phrase_disable) { viewModel.disablePhrase(p) }
                    }

                    PhraseState.DISABLED -> {
                        PhraseAction(R.string.iran_rules_phrase_enable) { viewModel.restorePhrase(p) }
                    }

                    PhraseState.YOURS -> {
                        PhraseAction(R.string.iran_rules_phrase_delete) { viewModel.restorePhrase(p) }
                    }
                }
            if (action != null) TextButton(onClick = action.run) { Text(stringResource(action.label)) }
        },
    )
}

@Composable
private fun PhraseFeedback(
    error: PhraseError?,
    detail: FamilyDetail,
) {
    val preview = detail.preview
    when {
        error != null -> {
            Text(phraseErrorLabel(error))
        }

        detail.rejected -> {
            Text(stringResource(R.string.iran_rules_error_rejected))
        }

        preview == null -> {
            Unit
        }

        preview.matched == 0 -> {
            Text(stringResource(R.string.iran_rules_test_none))
        }

        else -> {
            val head = stringResource(R.string.iran_rules_test_result, preview.matched, preview.scanned)
            Text(head + "\n" + preview.examples.joinToString("\n"))
        }
    }
}

private class PhraseAction(
    val label: Int,
    val run: () -> Unit,
)
