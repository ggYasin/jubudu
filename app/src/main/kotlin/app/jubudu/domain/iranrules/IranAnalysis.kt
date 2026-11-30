package app.jubudu.domain.iranrules

/** What the caller knows about a verification code in the message (the code extractor is not a dependency of the analyser). */
data class IranCodeSignal(
    val found: Boolean,
    /** `CODE`, or `HANDOVER` (a delivery hand-over code: never protects, spec 2.5.1). */
    val kind: Kind = Kind.CODE,
) {
    enum class Kind { CODE, HANDOVER }

    /** True when the `code` protect class applies (`requires_code=yes`: a code that is not a hand-over). */
    val protects: Boolean get() = found && kind == Kind.CODE

    companion object {
        val NONE = IranCodeSignal(found = false)
        val CODE = IranCodeSignal(found = true)
        val HANDOVER = IranCodeSignal(found = true, kind = Kind.HANDOVER)
    }
}

/** How a message was tied to a registry brand (spec 2.4 `brandKeys`). */
enum class BrandVia { SENDER_ID, NAME, DOMAIN }

/** A registry brand recognised in a message. */
data class BrandMatch(
    val key: String,
    val type: String,
    val via: Set<BrandVia>,
)

/**
 * One phrase that fired. Offsets: `ruleStart`/`ruleEnd` (end exclusive) are in the rule text; `origStart`/`origEnd` (end
 * exclusive) are in the ORIGINAL body (for highlighting in the "Why is this here?" sheet). The structural hit of a bulk sender
 * has [phraseId] `(bulk sender)` and offsets -1.
 */
data class PhraseHit(
    val family: String,
    val phraseId: String,
    val text: String,
    val strength: PackStrength,
    val role: String,
    val ruleStart: Int,
    val ruleEnd: Int,
    val origStart: Int,
    val origEnd: Int,
) {
    val isStructural: Boolean get() = role == ROLE_STRUCTURAL

    companion object {
        const val ROLE_STRUCTURAL = "structural"
        const val STRUCTURAL_ID = "(bulk sender)"
    }
}

/**
 * The analysis of one message (rules-port-spec 2.5.1): a pure function of the text, the sender and the code signal, computed once.
 * [families] holds, for every enabled block family that fired, its hits sorted by position; the order of the map is the pack's
 * family order (the decider does not depend on it).
 */
class IranAnalysis(
    /** The rule text the offsets refer to. */
    val ruleText: String,
    val senderKey: String,
    val senderType: IranSenderType,
    val isContact: Boolean,
    val code: IranCodeSignal,
    /** Every link of the text, including those to generic hosts. */
    val hasLink: Boolean,
    /** Registrable domains of the links that do not belong to the generic link hosts, in order, without repeats. */
    val linkDomains: List<String>,
    /** The brand owning [senderKey] as a sender id (any type, platforms included), or null. */
    val senderBrand: String?,
    /** Brands recognised by sender id, by name in the text, or by link domain (platforms only by sender id). */
    val brands: List<BrandMatch>,
    /** The first protect class that applies, or null. */
    val protectClass: String?,
    /** The phrases of [protectClass] that fired (empty for the structural classes). */
    val protectHits: List<PhraseHit>,
    val families: Map<String, List<PhraseHit>>,
    /** True when a `role=marker` phrase (the opt-out footer) fired in any enabled block family. */
    val optOutFooter: Boolean,
) {
    val brandKeys: Set<String> get() = brands.mapTo(LinkedHashSet()) { it.key }
    val brandTypes: Set<String> get() = brands.mapTo(LinkedHashSet()) { it.type }

    /**
     * The keys the relationship store is asked about (spec 2.4): `s:<sender key>`, `b:<brand key>` for the brands named or linked
     * (and the sender's own), `d:<domain>` for the link domains. The caller answers with a [RelationshipEvidence].
     */
    val relationshipKeys: List<String>
        get() = listOf("s:$senderKey") + brands.map { "b:${it.key}" } + linkDomains.map { "d:$it" }
}
