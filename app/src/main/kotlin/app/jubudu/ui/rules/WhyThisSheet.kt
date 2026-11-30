package app.jubudu.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.domain.iranrules.PackOutcome
import app.jubudu.domain.iranrules.RuleExplanation
import app.jubudu.domain.iranrules.WhyReason
import app.jubudu.ui.common.VerdictAction
import app.jubudu.ui.components.displayName

/** "Why is this here?": the category, the deciding rule in plain words, the matched phrases, and the verdict and edit buttons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhyThisSheet(
    messageId: Long,
    onDismiss: () -> Unit,
    onEditRule: (family: String) -> Unit,
    viewModel: WhyThisViewModel = hiltViewModel(),
) {
    LaunchedEffect(messageId) { viewModel.load(messageId) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        val w = ui ?: return@ModalBottomSheet
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.why_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.why_category, w.category.displayName()), style = MaterialTheme.typography.titleSmall)
            Text(reasonText(w.reason, w.ruleName))
            if (w.highlights.isNotEmpty()) {
                Text(stringResource(R.string.why_phrases), style = MaterialTheme.typography.labelLarge)
                val mark = MaterialTheme.colorScheme.tertiaryContainer
                Text(highlighted(w.body, w.highlights, mark))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.verdict(VerdictAction.NOT_SPAM, onDismiss) }) {
                    Text(stringResource(R.string.why_not_spam))
                }
                OutlinedButton(onClick = { viewModel.verdict(VerdictAction.SPAM, onDismiss) }) {
                    Text(stringResource(R.string.why_spam))
                }
            }
            RuleExplanation.familyOf(w.reason)?.let { family ->
                TextButton(onClick = { onEditRule(family) }) { Text(stringResource(R.string.why_edit_rule)) }
            }
        }
    }
}

private fun highlighted(
    body: String,
    ranges: List<IntRange>,
    color: androidx.compose.ui.graphics.Color,
) = buildAnnotatedString {
    var at = 0
    for (r in ranges.sortedBy { it.first }) {
        if (r.first < at) continue
        append(body.substring(at, r.first))
        withStyle(SpanStyle(background = color)) { append(body.substring(r.first, r.last + 1)) }
        at = r.last + 1
    }
    append(body.substring(at))
}

@Composable
private fun reasonText(
    reason: WhyReason,
    ruleName: String?,
): String {
    val arg: String? =
        when (reason) {
            is WhyReason.UserRule -> ruleName ?: reason.ruleId
            is WhyReason.Protected -> familyLabel(reason.name)
            is WhyReason.Family -> familyLabel(reason.name)
            is WhyReason.OtherRule -> reason.id
            else -> null
        }
    val res = reasonRes(reason)
    return if (arg == null) stringResource(res) else stringResource(res, arg)
}

private fun reasonRes(reason: WhyReason): Int =
    when (reason) {
        WhyReason.ManualChoice -> R.string.why_manual
        WhyReason.ConversationSpam -> R.string.why_conv_spam
        WhyReason.ConversationNotSpam -> R.string.why_conv_not_spam
        is WhyReason.UserRule -> R.string.why_user_rule
        is WhyReason.Protected -> R.string.why_protected
        is WhyReason.Family -> if (reason.outcome == PackOutcome.SPAM) R.string.why_family_spam else R.string.why_family_promo
        is WhyReason.Stage -> stageRes(reason.stage)
        is WhyReason.OtherRule -> R.string.why_other_rule
        WhyReason.NoRule -> R.string.why_no_rule
    }

private fun stageRes(stage: String): Int =
    when (stage) {
        "@directory" -> R.string.why_stage_directory
        "@code" -> R.string.why_stage_code
        "@scam" -> R.string.why_stage_scam
        "@contact" -> R.string.why_stage_contact
        "@invariant" -> R.string.why_stage_invariant
        else -> R.string.why_no_rule
    }
