package app.jubudu.domain.rules

import app.jubudu.data.rules.RuleDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Which of the two inventories an export covers. */
enum class VerdictKind(
    val id: String,
    val title: String,
) {
    MARKED_SPAM_NO_RULE("marked_spam_no_rule", "Messages marked as spam that no spam rule matched"),
    MARKED_NOT_SPAM_RULE_MATCHED("marked_not_spam_rule_matched", "Messages marked as not spam that a spam rule matched"),
}

/** Options of the inventory export. */
data class VerdictExportOptions(
    /** Append the user's rules and the ids and names of the matching built-in rules. */
    val includeRules: Boolean = false,
    /** Replace every digit by [VerdictExporter.MASK_DIGIT] and cut links to their host. */
    val maskDigits: Boolean = false,
)

/**
 * Plain-text and JSON export of an inventory, meant to be pasted into a prompt for writing
 * better regexes. Dates are rendered by the caller's [dateLabel] (the app's own date helpers);
 * the JSON carries the raw epoch milliseconds only.
 */
object VerdictExporter {
    const val MASK_DIGIT = '0'

    private val link = Regex("""(?i)\b(?:https?://|www\.)([^\s/?#]+)[^\s]*""")

    /** Every Unicode digit becomes [MASK_DIGIT]; links are cut to their host (digits of the host are masked too). */
    fun mask(text: String): String {
        val cut = link.replace(text) { it.groupValues[1] }
        val sb = StringBuilder(cut.length)
        for (c in cut) sb.append(if (c.isDigit()) MASK_DIGIT else c)
        return sb.toString()
    }

    fun toText(
        kind: VerdictKind,
        entries: List<VerdictEntry>,
        options: VerdictExportOptions,
        userRules: List<RuleDefinition>,
        dateLabel: (Long) -> String,
    ): String {
        val m = { s: String -> if (options.maskDigits) mask(s) else s }
        val sb = StringBuilder()
        sb.append("${kind.title} (${entries.size})\n")
        entries.forEachIndexed { i, e ->
            sb.append("\n[${i + 1}] ${dateLabel(e.message.timestamp)} | ${m(e.message.sender)}\n")
            e.rule?.let { sb.append("Rule: ${it.name ?: it.id} (${it.id})\n") }
            sb.append("${m(e.message.body)}\n")
        }
        if (options.includeRules) {
            val (users, builtins) = rulesFor(entries, userRules)
            sb.append("\nMy current rules (JSON):\n")
            sb.append(PRETTY.encodeToString(JsonElement.serializer(), JsonArray(users.map(::ruleJson))))
            sb.append("\n\nBuilt-in rules that matched (id: name):\n")
            builtins.forEach { (id, name) -> sb.append("$id: ${name.orEmpty()}\n") }
        }
        return sb.toString()
    }

    fun toText(
        kind: VerdictKind,
        entries: List<VerdictEntry>,
        options: VerdictExportOptions,
        userRules: List<RuleDefinition>,
        dateLabel: (Long) -> String,
    ): String {
        val m = { s: String -> if (options.maskDigits) mask(s) else s }
        val sb = StringBuilder()
        sb.append(kind.title).append(" (").append(entries.size).append(")\n")
        entries.forEachIndexed { i, e ->
            sb.append("\n[").append(i + 1).append("] ")
            sb.append(dateLabel(e.message.timestamp)).append(" | ").append(m(e.message.sender)).append('\n')
            e.rule?.let { sb.append("Rule: ").append(it.name ?: it.id).append(" (").append(it.id).append(")\n") }
            sb.append(m(e.message.body)).append('\n')
        }
        if (options.includeRules) {
            val (users, builtins) = rulesFor(entries, userRules)
            sb.append("\nMy current rules (JSON):\n")
            sb.append(PRETTY.encodeToString(JsonElement.serializer(), JsonArray(users.map(::ruleJson)))).append('\n')
            sb.append("\nBuilt-in rules that matched (id: name):\n")
            builtins.forEach { sb.append(it.first).append(": ").append(it.second ?: "").append('\n') }
        }
        return sb.toString()
    }

    fun toJson(
        kind: VerdictKind,
        entries: List<VerdictEntry>,
        options: VerdictExportOptions,
        userRules: List<RuleDefinition>,
    ): String {
        val m = { s: String -> if (options.maskDigits) mask(s) else s }
        val doc =
            buildJsonObject {
                put("kind", kind.id)
                put(
                    "messages",
                    JsonArray(
                        entries.map { e ->
                            buildJsonObject {
                                put("timestamp", e.message.timestamp)
                                put("sender", m(e.message.sender))
                                put("body", m(e.message.body))
                                put(
                                    "rule",
                                    e.rule?.let { r ->
                                        buildJsonObject {
                                            put("id", r.id)
                                            put("name", r.name?.let(::JsonPrimitive) ?: JsonNull)
                                        }
                                    } ?: JsonNull,
                                )
                            }
                        },
                    ),
                )
                if (options.includeRules) {
                    val (users, builtins) = rulesFor(entries, userRules)
                    put("userRules", JsonArray(users.map(::ruleJson)))
                    put(
                        "matchedBuiltinRules",
                        JsonArray(
                            builtins.map { (id, name) ->
                                buildJsonObject {
                                    put("id", id)
                                    put("name", name?.let(::JsonPrimitive) ?: JsonNull)
                                }
                            },
                        ),
                    )
                }
            }
        return PRETTY.encodeToString(JsonObject.serializer(), doc)
    }

    private fun rulesFor(
        entries: List<VerdictEntry>,
        userRules: List<RuleDefinition>,
    ): Pair<List<RuleDefinition>, List<Pair<String, String?>>> {
        val userIds = userRules.map { it.id }.toSet()
        val builtins =
            entries
                .mapNotNull { it.rule }
                .filter { it.id !in userIds }
                .distinctBy { it.id }
                .map { it.id to it.name }
        return userRules to builtins
    }

    private fun ruleJson(rule: RuleDefinition): JsonElement = PRETTY.encodeToJsonElement(RuleDefinition.serializer(), rule)

    private val PRETTY = Json { prettyPrint = true }
}
