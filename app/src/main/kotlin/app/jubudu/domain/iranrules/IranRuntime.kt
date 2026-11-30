package app.jubudu.domain.iranrules

import java.util.concurrent.ConcurrentHashMap

/**
 * Where the Iranian pack applies (brief WO-int-01): the phone or SIM region is Iran, or the message itself is Persian.
 * Everything else keeps the generic pipeline.
 */
object IranRegion {
    fun applies(
        regionIso: String?,
        body: String?,
    ): Boolean = regionIso.equals("IR", ignoreCase = true) || isPersian(body)

    fun isPersian(body: String?): Boolean {
        if (body.isNullOrEmpty()) return false
        for (c in body) if (c.code in 0x0600..0x06FF || c.code in 0xFB50..0xFDFF || c.code in 0xFE70..0xFEFE) return true
        return false
    }
}

/**
 * Relationship evidence (rules-port-spec 2.4) held in memory only, derived from the stored messages (no table): key to the
 * earliest evidence time. Thread safe; warmed at start, updated on receive and send.
 */
class IranRelationshipIndex {
    @Volatile
    private var firstAt = ConcurrentHashMap<String, Long>()

    val size: Int get() = firstAt.size

    /** Atomically takes over the evidence of [other] (a rebuild is made aside, so readers never see a half-empty index). */
    fun replaceWith(other: IranRelationshipIndex) {
        val merged = ConcurrentHashMap(other.firstAt)
        for ((k, v) in firstAt) merged.merge(k, v) { a, b -> if (b < a) b else a }
        firstAt = merged
    }

    fun record(
        keys: Collection<String>,
        at: Long,
    ) {
        for (k in keys) firstAt.merge(k, at) { old, new -> if (new < old) new else old }
    }

    /**
     * ARRIVAL (live): only evidence strictly before [timestamp] counts; HISTORY (import, re-sort): any evidence counts.
     * [keys] are in the order `s:`, `b:`, `d:`, so the first present key names the way in.
     */
    fun lookup(
        keys: List<String>,
        timestamp: Long,
        history: Boolean,
    ): RelationshipEvidence {
        for (k in keys) {
            val at = firstAt[k] ?: continue
            if (history || at < timestamp) {
                return RelationshipEvidence(present = true, via = if (k.startsWith("s:")) "s" else k, since = at)
            }
        }
        return RelationshipEvidence.NONE
    }

    /** The keys a received message gives evidence to, or empty when it is no evidence (spec 2.4 "Evidence" 1). */
    fun evidenceKeys(
        analysis: IranAnalysis,
        pack: IranPack,
    ): List<String> {
        val cls = analysis.protectClass ?: return emptyList()
        if (cls !in pack.relationshipFrom) return emptyList()
        val notEvidence =
            pack.notEvidence.any { phrase ->
                phrase.compiled.pattern
                    .matcher(analysis.ruleText)
                    .find()
            }
        if (notEvidence) return emptyList()
        val keys = ArrayList<String>()
        keys.add("s:${analysis.senderKey}")
        analysis.brands.filter { BrandVia.SENDER_ID in it.via }.forEach { keys.add("b:${it.key}") }
        if (cls != "service" && analysis.brands.size < MAX_BRANDS) {
            analysis.brands.filter { BrandVia.SENDER_ID !in it.via }.forEach { keys.add("b:${it.key}") }
        }
        if (analysis.linkDomains.size < MAX_DOMAINS) analysis.linkDomains.forEach { keys.add("d:$it") }
        return keys
    }

    /** Records the evidence of one received message; returns whether it was evidence. */
    fun recordReceived(
        analysis: IranAnalysis,
        pack: IranPack,
        at: Long,
    ): Boolean {
        val keys = evidenceKeys(analysis, pack)
        if (keys.isEmpty()) return false
        record(keys, at)
        return true
    }

    /** A message the user sent to [senderKey]: evidence for that key unless it is a bare opt-out reply. */
    fun recordSent(
        senderKey: String,
        body: String,
        at: Long,
    ): Boolean {
        if (senderKey.isEmpty() || isOptOutReply(RuleText.of(body))) return false
        record(listOf("s:$senderKey"), at)
        return true
    }

    companion object {
        private const val MAX_BRANDS = 3
        private const val MAX_DOMAINS = 3
        private val OPT_OUT = Regex("^(?:لغو|off|stop|[0-9]{1,6}|لغو ?[0-9]+|[A-Za-z]{1,5})$", RegexOption.IGNORE_CASE)

        fun isOptOutReply(ruleText: String): Boolean = OPT_OUT.matches(ruleText.trim())

        /** The process-wide instance (the repository and the send path share it). */
        val shared = IranRelationshipIndex()
    }
}

/** One loaded pack with everything built from it, shared by a whole run (live message, import, re-sort). */
class IranRuntime(
    val pack: IranPack,
    val relationship: IranRelationshipIndex,
    /** The owner settings over the pack's defaults (the app has no settings screen for them yet). */
    val settings: IranSettings = IranSettings.of(pack),
) {
    val analyser: IranAnalyser = IranAnalyser(pack)
    val extractor: CodeExtractor? get() = pack.codeExtractor
}

/** What the categorizer needs to run the Iranian stage for one message. */
class IranInput(
    val runtime: IranRuntime,
    val senderKey: String,
    val timestampMs: Long,
    /** True for a live arrival (only earlier evidence counts), false for import and re-sort (whole history). */
    val arrival: Boolean,
    val switches: ConversationSwitches = ConversationSwitches.DEFAULT,
    /** The conversation is marked "never retrieve codes" (F24): the extractor finds nothing. */
    val neverRetrieveCodes: Boolean = false,
    /** Called with the analysis of the message once, so the host can record relationship evidence. */
    val onAnalysis: ((IranAnalysis) -> Unit)? = null,
)
