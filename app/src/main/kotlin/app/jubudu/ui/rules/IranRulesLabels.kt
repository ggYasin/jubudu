package app.jubudu.ui.rules

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.jubudu.R
import app.jubudu.domain.iranrules.PackOutcome
import app.jubudu.domain.iranrules.PackStrength
import app.jubudu.domain.iranrules.PhraseError

/** Display name of a pack family or protect class; a name this build does not know is shown as it is. */
@Composable
internal fun familyLabel(name: String): String {
    @StringRes val res =
        when (name) {
            "charity-religious" -> R.string.iran_family_charity_religious
            "gambling" -> R.string.iran_family_gambling
            "marketing" -> R.string.iran_family_marketing
            "operator-offer" -> R.string.iran_family_operator_offer
            "political" -> R.string.iran_family_political
            "scam" -> R.string.iran_family_scam
            "state-broadcast" -> R.string.iran_family_state_broadcast
            "vas" -> R.string.iran_family_vas
            "bank" -> R.string.iran_class_bank
            "code" -> R.string.iran_class_code
            "contact" -> R.string.iran_class_contact
            "missedcall" -> R.string.iran_class_missedcall
            "order" -> R.string.iran_class_order
            "public-safety" -> R.string.iran_class_public_safety
            "service" -> R.string.iran_class_service
            else -> 0
        }
    return if (res == 0) name else stringResource(res)
}

@Composable
internal fun strengthLabel(s: PackStrength?): String? =
    when (s) {
        PackStrength.STRONG -> stringResource(R.string.iran_rules_strength_strong)
        PackStrength.MEDIUM -> stringResource(R.string.iran_rules_strength_medium)
        PackStrength.WEAK -> stringResource(R.string.iran_rules_strength_weak)
        null -> null
    }

@Composable
internal fun outcomeLabel(o: PackOutcome?): String =
    when (o) {
        PackOutcome.SPAM -> stringResource(R.string.iran_rules_outcome_spam)
        PackOutcome.PROMO -> stringResource(R.string.iran_rules_outcome_promo)
        PackOutcome.OK -> stringResource(R.string.iran_rules_outcome_ok)
        null -> stringResource(R.string.iran_rules_outcome_setting)
    }

@Composable
internal fun settingTitle(key: String): String =
    when (key) {
        "state_broadcast" -> stringResource(R.string.iran_setting_state_broadcast)
        "political_rally_outcome" -> stringResource(R.string.iran_setting_political_rally_outcome)
        "charity_appeal_outcome" -> stringResource(R.string.iran_setting_charity_appeal_outcome)
        "footer_number_senders" -> stringResource(R.string.iran_setting_footer_number_senders)
        else -> key
    }

@Composable
internal fun settingValueLabel(value: String): String =
    when (value.lowercase()) {
        "promo" -> stringResource(R.string.iran_value_promo)
        "ok" -> stringResource(R.string.iran_value_ok)
        "spam" -> stringResource(R.string.iran_value_spam)
        "promotions" -> stringResource(R.string.iran_value_promotions)
        "on" -> stringResource(R.string.iran_value_on)
        "off" -> stringResource(R.string.iran_value_off)
        else -> value
    }

@Composable
internal fun phraseErrorLabel(e: PhraseError): String =
    stringResource(
        when (e) {
            PhraseError.EMPTY -> R.string.iran_rules_error_empty
            PhraseError.TOO_LONG -> R.string.iran_rules_error_too_long
            PhraseError.LINE_BREAK -> R.string.iran_rules_error_line_break
            PhraseError.FORBIDDEN_CHAR -> R.string.iran_rules_error_forbidden
            PhraseError.TOO_MANY_GAPS -> R.string.iran_rules_error_gaps
            PhraseError.ADJACENT_QUANTIFIERS -> R.string.iran_rules_error_adjacent
            PhraseError.TOO_SHORT_LITERAL -> R.string.iran_rules_error_short
        },
    )
