package app.jubudu.data.rules

import app.jubudu.data.db.RuleEntity
import kotlinx.serialization.json.Json

/**
 * Parses a user-supplied rules JSON document into user rule rows.
 *
 * Imported rules are persisted and then evaluated against EVERY incoming
 * message, so this is the trust boundary for community/user rule content:
 * documents with too many rules, oversized patterns, or patterns wrapped in a
 * leading `.*`/`[\s\S]*` (a known catastrophic-backtracking shape that is also
 * redundant, since the engine already searches anywhere in the body) are
 * rejected with a descriptive error before anything reaches the database.
 */
class RuleImporter(
    private val json: Json,
) {
    /**
     * Parses [text] as a rules document and returns the rows to insert.
     *
     * @throws IllegalArgumentException when the document cannot be parsed or
     * fails validation.
     */
    fun import(text: String): List<RuleEntity> = importWithWarnings(text).rows

    /** Rows to insert plus the non-blocking [RegexPolicy] findings for the user's rules. */
    data class ImportResult(
        val rows: List<RuleEntity>,
        val warnings: List<String>,
    )

    /**
     * Like [import], and also returns policy WARNINGS (`\d \w \b \s`, unbounded
     * lookbehind, `\p{IsArabic}`; see [RegexPolicy]). Warnings never reject a rule.
     */
    fun importWithWarnings(text: String): ImportResult {
        val document =
            try {
                json.decodeFromString(RuleDocument.serializer(), text)
            } catch (e: Exception) {
                throw IllegalArgumentException("Not a valid rules document", e)
            }
        require(document.rules.size <= MAX_RULES_PER_IMPORT) {
            "Too many rules: ${document.rules.size} (maximum $MAX_RULES_PER_IMPORT per import)"
        }
        val warnings = ArrayList<String>()
        for (rule in document.rules) {
            val m = rule.match
            require(m.bodyMustNotMatch.size <= MAX_NEGATIVE_PATTERNS && m.senderMustNotMatch.size <= MAX_NEGATIVE_PATTERNS) {
                "Rule '${rule.id}': at most $MAX_NEGATIVE_PATTERNS body_must_not_match and $MAX_NEGATIVE_PATTERNS " +
                    "sender_must_not_match patterns"
            }
            val fields =
                listOf("sender_pattern" to listOfNotNull(m.senderPattern), "body_pattern" to listOfNotNull(m.bodyPattern)) +
                    listOf("body_must_not_match" to m.bodyMustNotMatch, "sender_must_not_match" to m.senderMustNotMatch)
            for ((field, patterns) in fields) {
                for (pattern in patterns) {
                    validatePattern(rule.id, pattern)
                    RegexPolicy.violations(pattern).forEach { warnings += "Rule '${rule.id}' $field $it" }
                }
            }
        }
        return ImportResult(document.rules.map { it.toEntity(json, RuleSources.USER) }, warnings)
    }

    private fun validatePattern(
        ruleId: String,
        pattern: String?,
    ) {
        if (pattern == null) return
        patternProblem(pattern)?.let { throw IllegalArgumentException("Rule '$ruleId': $it") }
    }

    companion object {
        /** Upper bound on rules per imported document. */
        const val MAX_RULES_PER_IMPORT = 200

        /** Upper bound on a single regex pattern's length. */
        const val MAX_PATTERN_LENGTH = 512

        /** Upper bound on the entries of each negative list (`body_must_not_match`, `sender_must_not_match`). */
        const val MAX_NEGATIVE_PATTERNS = 20

        /**
         * Why [pattern] is not acceptable as a rule regex (length cap, leading
         * catch-all wrapper), or null. Shared with the rule wizard so that
         * nothing it saves is rejected when its export is imported again.
         */
        fun patternProblem(pattern: String): String? =
            when {
                pattern.length > MAX_PATTERN_LENGTH -> {
                    "pattern is ${pattern.length} characters (maximum $MAX_PATTERN_LENGTH)"
                }

                LEADING_WRAPPER.containsMatchIn(pattern) -> {
                    "pattern must not start with '.*' or '[\\s\\S]*' - " +
                        "matching already searches anywhere in the message, and such wrappers " +
                        "cause catastrophic regex backtracking"
                }

                else -> {
                    null
                }
            }

        /**
         * A `.*` / `.+` / `[\s\S]*` style wrapper at the very start of the
         * pattern (optionally after inline flag groups like `(?i)`).
         */
        private val LEADING_WRAPPER =
            Regex("""^(?:\(\?[a-zA-Z]+\))*(?:\.[*+]|\[\\s\\S\][*+]|\[\\S\\s\][*+])""")
    }
}
