package app.jubudu.data.rules

/**
 * Which bundled rules the app loads. The asset still carries the upstream
 * India, Pakistan and Vietnam packs (their tests use them), but only the
 * region-independent English rules and Iranian rules reach the rules table.
 */
object BundledRuleScope {
    /** Stored with the reseed marker: bump on every change to [keeps]. */
    const val VERSION = "scope-1"

    /** The rules of `rules/india/generic` share this prefix ... */
    private const val GENERIC_PREFIX = "generic-"

    /** ... except these. */
    private val GENERIC_IDS = setOf("atm-withdrawal-01")

    private const val IRAN_PREFIX = "ir-"

    fun keeps(rule: RuleDefinition): Boolean =
        rule.id.startsWith(GENERIC_PREFIX) || rule.id.startsWith(IRAN_PREFIX) || rule.id in GENERIC_IDS
}
