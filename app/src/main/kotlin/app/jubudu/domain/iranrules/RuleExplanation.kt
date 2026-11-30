package app.jubudu.domain.iranrules

/** The deciding rule of a stored `matchedRuleId`, in terms the "Why is this here?" sheet words in plain language. */
sealed interface WhyReason {
    /** The user's own choice on this message (`userCategory`). */
    data object ManualChoice : WhyReason

    data object ConversationSpam : WhyReason

    data object ConversationNotSpam : WhyReason

    data class UserRule(
        val ruleId: String,
    ) : WhyReason

    /** A protect class kept the message; [name] is the class (`bank`, `code`, ...). */
    data class Protected(
        val name: String,
    ) : WhyReason

    /** A block family decided; [outcome] is its result, [variant] the id tail (`campaign`, `marker`, `weak`) or null. */
    data class Family(
        val name: String,
        val outcome: PackOutcome,
        val variant: String?,
    ) : WhyReason

    /** A stage of the categorizer other than the Iranian rules (`@directory`, `@code`, `@scam`, `@contact`, `@none`, `@invariant`). */
    data class Stage(
        val stage: String,
    ) : WhyReason

    /** A bundled or older rule id of another shape. */
    data class OtherRule(
        val id: String,
    ) : WhyReason

    data object NoRule : WhyReason
}

object RuleExplanation {
    /**
     * Maps [matchedRuleId] (and a manual choice, which wins over everything) to a reason. Family names of old ids are brought to the
     * current name through [renamed] ([IranRuleIds.resolve]). Never throws.
     */
    fun of(
        matchedRuleId: String?,
        hasManualChoice: Boolean,
        renamed: Map<String, String> = emptyMap(),
    ): WhyReason {
        if (hasManualChoice) return WhyReason.ManualChoice
        val id = IranRuleIds.resolve(matchedRuleId, renamed)
        if (id.isNullOrBlank()) return WhyReason.NoRule
        return when {
            id == "conv:spam" -> WhyReason.ConversationSpam
            id == "conv:not-spam" -> WhyReason.ConversationNotSpam
            id.startsWith("user:") -> WhyReason.UserRule(id.removePrefix("user:"))
            id.startsWith("@") -> WhyReason.Stage(id)
            id.startsWith("ir:protect:") || id.startsWith("ir:ok:") -> WhyReason.Protected(id.split(':').getOrElse(2) { "" })
            id.startsWith("ir:family:") -> family(id, "ir:family:", PackOutcome.SPAM)
            id.startsWith("ir:promo:") -> family(id, "ir:promo:", PackOutcome.PROMO)
            else -> WhyReason.OtherRule(id)
        }
    }

    private fun family(
        id: String,
        prefix: String,
        outcome: PackOutcome,
    ): WhyReason {
        val rest = id.removePrefix(prefix)
        val name = rest.substringBefore(':')
        if (name.isEmpty()) return WhyReason.OtherRule(id)
        return WhyReason.Family(name, outcome, rest.substringAfter(':', "").ifEmpty { null })
    }

    /** The family or class whose phrases explain [reason] (for the highlight and "Edit this rule"), or null. */
    fun familyOf(reason: WhyReason): String? =
        when (reason) {
            is WhyReason.Family -> reason.name
            is WhyReason.Protected -> reason.name
            else -> null
        }
}
