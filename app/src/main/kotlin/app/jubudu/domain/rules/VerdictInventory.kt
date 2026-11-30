package app.jubudu.domain.rules

import app.jubudu.data.db.MessageEntity
import app.jubudu.data.rules.RuleDefinition
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.model.Category

/** The rule a message matched when it was last classified, as it reads in the CURRENT rule set. */
data class MatchedRule(
    val id: String,
    val name: String?,
    val category: Category,
)

/** One inventory row: the message and, when a real rule decided it, that rule. */
data class VerdictEntry(
    val message: MessageEntity,
    val rule: MatchedRule?,
)

/**
 * The two inventories behind the manual choices.
 *
 * - [markedSpamNoRule] (F11): marked Spam, and the classifier's own result is not spam.
 * - [markedNotSpamRuleMatched] (F23): marked Not spam, and a spam rule (or the scam
 *   heuristic) matched.
 *
 * Membership is decided against the rule set passed in, not at the time of the choice.
 */
data class VerdictInventory(
    val markedSpamNoRule: List<VerdictEntry> = emptyList(),
    val markedNotSpamRuleMatched: List<VerdictEntry> = emptyList(),
    /** Enabled user rules and the matched built-in rules, for the "Include my current rules" export. */
    val userRules: List<RuleDefinition> = emptyList(),
) {
    companion object {
        fun build(
            messages: List<MessageEntity>,
            userRules: List<RuleDefinition>,
            builtinRules: List<RuleDefinition>,
        ): VerdictInventory {
            val byId = HashMap<String, RuleDefinition>()
            builtinRules.forEach { byId[it.id] = it }
            userRules.forEach { byId[it.id] = it } // a user rule owns its id
            val spamNoRule = mutableListOf<VerdictEntry>()
            val notSpamMatched = mutableListOf<VerdictEntry>()
            for (m in messages) {
                // Outgoing rows (a pending send carries a reserved marker in matchedRuleId) never count.
                if (m.isOutgoing) continue
                val choice = m.userCategory ?: continue
                val id = m.matchedRuleId
                val rule = id?.let { byId[it] }
                val matched = rule?.let { MatchedRule(it.id, it.name, RuleEngine.categoryOf(it.action.category)) }
                val ruleSaysSpam =
                    when {
                        id == MessageCategorizer.STAGE_SCAM -> true
                        rule != null -> matched!!.category == Category.SPAM
                        else -> false
                    }
                if (choice == Category.SPAM) {
                    if (!ruleSaysSpam) spamNoRule += VerdictEntry(m, matched)
                } else if (ruleSaysSpam) {
                    notSpamMatched += VerdictEntry(m, matched)
                }
            }
            return VerdictInventory(spamNoRule, notSpamMatched, userRules)
        }
    }
}
