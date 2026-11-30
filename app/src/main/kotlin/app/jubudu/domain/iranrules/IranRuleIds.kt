package app.jubudu.domain.iranrules

/**
 * Stored `matchedRuleId` values of the Iranian rules (contract in docs/adding-rules.md). The prefix tells the outcome:
 * `ir:family:` SPAM, `ir:promo:` PROMO, `ir:ok:` and `ir:protect:` OK. The family or class name is part of the id, so a
 * family renamed by a pack update (`renamed.<old>=<new>`) leaves old ids behind; [resolve] maps them to the current name.
 */
object IranRuleIds {
    private val PREFIXES = listOf("ir:family:", "ir:promo:", "ir:ok:", "ir:protect:")
    private const val MAX_CHAIN = 16

    /**
     * [id] with its family or class name mapped through [renamed] (old name to new name, chains followed, cycles stop). Ids of
     * other namespaces (`user:`, `conv:`, the categorizer's `@...`), ids of unknown shape and null come back unchanged.
     */
    fun resolve(
        id: String?,
        renamed: Map<String, String>,
    ): String? {
        if (id == null || renamed.isEmpty()) return id
        val prefix = PREFIXES.firstOrNull { id.startsWith(it) } ?: return id
        val rest = id.substring(prefix.length)
        val name = rest.substringBefore(':')
        val detail = rest.substring(name.length)
        var current = name
        var steps = 0
        while (steps++ < MAX_CHAIN) current = renamed[current]?.takeIf { it != current } ?: break
        return prefix + current + detail
    }
}
