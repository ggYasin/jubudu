package app.jubudu.domain.iranrules

import app.jubudu.domain.text.PersianText
import java.security.MessageDigest

/** A row of `rule_overlay` as the merge sees it (spec 5.3). Plain data, no Room types. */
data class OverlayRow(
    val family: String,
    val phraseId: String,
    val text: String,
    val action: String,
    val createdAt: Long = 0L,
    /** Outcome override of an [ACTION_OUTCOME] row (shipped phrase) or of an ADD row (the added phrase); null = the family's. */
    val outcome: String? = null,
) {
    companion object {
        const val ACTION_ADD = "ADD"
        const val ACTION_DISABLE = "DISABLE"
        const val ACTION_OUTCOME = "OUTCOME"
    }
}

/** A row of `family_switch`. */
data class FamilySwitchRow(
    val family: String,
    val enabled: Boolean,
    val outcomeOverride: String? = null,
)

/** The user's overlay: edits of pack entries and family switches. */
data class IranOverlay(
    val rows: List<OverlayRow> = emptyList(),
    val switches: List<FamilySwitchRow> = emptyList(),
) {
    companion object {
        val EMPTY = IranOverlay()
    }
}

/** Why an edit of the pack is not allowed (typed, so the repository and the backup restore say the same thing). */
enum class Rejection {
    /** Protect classes cannot be switched off, disabled, removed or given an outcome: only ADD (spec 5.1). */
    PROTECT_CLASS,

    /** Outcome overrides and switches exist on block families only. */
    NOT_BLOCK_FAMILY,

    /** The outcome is not one the family allows. */
    OUTCOME_NOT_ALLOWED,

    /** The class has no phrase list (code, contact): an added phrase would do nothing. */
    NO_PHRASE_LIST,

    /** The user phrase failed [OverlayPhrases.validate]. */
    INVALID_PHRASE,
}

/** Why [OverlayPhrases.validate] refused a phrase. */
enum class PhraseError {
    EMPTY,
    TOO_LONG,
    LINE_BREAK,

    /** One of `( ) [ ] | \`: never part of a pack phrase (build check 3). */
    FORBIDDEN_CHAR,
    TOO_MANY_GAPS,

    /** Two quantified tokens (`{n}`, `{gap}`) with no literal between them: backtracking blow-up. */
    ADJACENT_QUANTIFIERS,

    /** The longest literal piece has fewer than [OverlayPhrases.MIN_LITERAL] characters. */
    TOO_SHORT_LITERAL,
}

/** A checked user phrase: [text] is the canonical form, or null with the [error]. */
class ValidatedPhrase(
    val text: String?,
    val error: PhraseError?,
)

/** Phrase ids and the ONE validation of user-written phrases (spec 3.6, 5.3: same compiler, never raw regex). */
object OverlayPhrases {
    const val MAX_LENGTH = 120
    const val MAX_GAPS = 2
    const val MIN_LITERAL = 2
    private val FORBIDDEN = "()[]|\\"
    private val QUANT = Regex("""\{n\}|\{gap\}""")

    /** `<first 8 hex digits of SHA-256 of the phrase text>`, as used in shipped ids. */
    fun hash8(text: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return d.take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** The id of an added phrase: it depends on the (canonical) text only, so a duplicate add is the same row. */
    fun addedId(canonicalText: String): String = "add:" + hash8(canonicalText)

    /**
     * Normalises (rule text normalisation and fold, ASCII letters lower case, trimmed) and checks a user phrase. Rules: not
     * empty, at most [MAX_LENGTH] characters, one line, none of `( ) [ ] | \`, at most [MAX_GAPS] `{gap}`, no two `{n}`/`{gap}`
     * with nothing but `~` between them (or only spaces between two gaps), a longest literal piece of at least [MIN_LITERAL]
     * characters. Every shape accepted here evaluates in time linear-ish in the input (bounded by 25 x 25 per position).
     */
    fun validate(input: String): ValidatedPhrase {
        val folded = RuleText.fold(PersianText.normalizeText(input)).trim()

        fun bad(e: PhraseError) = ValidatedPhrase(null, e)
        if (folded.isEmpty()) return bad(PhraseError.EMPTY)
        if (folded.length > MAX_LENGTH) return bad(PhraseError.TOO_LONG)
        if (folded.any { it == '\n' || it == '\r' }) return bad(PhraseError.LINE_BREAK)
        if (folded.any { it in FORBIDDEN }) return bad(PhraseError.FORBIDDEN_CHAR)
        val sb = StringBuilder(folded.length)
        for (c in folded) sb.append(if (c in 'A'..'Z') c + 32 else c)
        val text = sb.toString()
        val tokens = QUANT.findAll(text).toList()
        if (tokens.count { it.value == "{gap}" } > MAX_GAPS) return bad(PhraseError.TOO_MANY_GAPS)
        for (k in 0 until tokens.size - 1) {
            val a = tokens[k]
            val b = tokens[k + 1]
            val between = text.substring(a.range.last + 1, b.range.first)
            val stripped = between.replace("~", "")
            if (stripped.isEmpty() || (a.value == "{gap}" && b.value == "{gap}" && stripped.isBlank())) {
                return bad(PhraseError.ADJACENT_QUANTIFIERS)
            }
        }
        if (PhraseCompiler.compile(text).literal.length < MIN_LITERAL) return bad(PhraseError.TOO_SHORT_LITERAL)
        return ValidatedPhrase(text, null)
    }

    /** The canonical form of a usable user phrase, or null (see [validate]). */
    fun canonical(input: String): String? = validate(input).text

    /** The section a user phrase gets (spec 5.3): medium for block families, strength of the family when it has one, none elsewhere. */
    fun userSection(family: PackFamily): Map<String, String> =
        if (family.kind == "block") mapOf("strength" to (family.header["strength"] ?: "medium")) else emptyMap()
}

/** The one place that says which edits a family takes (spec 5.1): used by the merge, the repository and the backup restore. */
object OverlayPolicy {
    /** Null when [row] may be applied to [family] (null family: not judged here, the merge reports it as gone). */
    fun check(
        family: PackFamily?,
        row: OverlayRow,
    ): Rejection? {
        if (family == null) return null
        return when (row.action) {
            OverlayRow.ACTION_DISABLE -> if (family.isProtect) Rejection.PROTECT_CLASS else null
            OverlayRow.ACTION_OUTCOME -> outcomeCheck(family, PackOutcome.parse(row.outcome))
            OverlayRow.ACTION_ADD -> if (family.isProtect && family.phrases.isEmpty()) Rejection.NO_PHRASE_LIST else null
            else -> null
        }
    }

    fun outcomeCheck(
        family: PackFamily,
        outcome: PackOutcome?,
    ): Rejection? =
        when {
            family.isProtect -> Rejection.PROTECT_CLASS
            !family.isBlock -> Rejection.NOT_BLOCK_FAMILY
            outcome == null || outcome !in family.allowedOutcomes -> Rejection.OUTCOME_NOT_ALLOWED
            else -> null
        }

    /** Whether the family may be switched off. */
    fun switchCheck(family: PackFamily): Rejection? =
        when {
            family.isProtect -> Rejection.PROTECT_CLASS
            !family.isBlock -> Rejection.NOT_BLOCK_FAMILY
            else -> null
        }
}

/**
 * Merge rules of spec 5.3: effective pack = bundled pack + overlay. Pure: no database, no Android.
 * Protect classes take ADD only; the user's own ADD rows are never dropped for good (they stay as reported problems).
 */
object IranPackMerge {
    /** The bundled pack converted once: compiled lazily, shared by every merge. */
    class Base(
        val asset: IranPackAsset,
        val families: List<PackFamily>,
        val brands: List<PackBrand>,
        val notEvidence: List<PackPhrase>,
        val cache: TextCache,
    )

    /** Converts the parsed asset. Sender ids are keyed exactly as `SenderNormalizer.normalize` does ([normalizeSenderId]). */
    fun base(
        asset: IranPackAsset,
        normalizeSenderId: (String) -> String,
    ): Base {
        val cache = TextCache()
        val families =
            asset.families.map { f ->
                val single = f.kind == "keywords"
                PackFamily(
                    file = f.file,
                    kind = f.kind,
                    name = f.name,
                    header = f.header,
                    phrases = f.phrases.map { shipped(it, single, cache) },
                    weak = f.header["weak"]?.let { PackSection.compileList(it, false, cache) }.orEmpty(),
                )
            }
        val brands =
            asset.brands.map { b ->
                PackBrand(
                    key = b.key,
                    type = b.type,
                    names = b.names.map { cache.intern(it.text, it.regex, PhraseCompiler.compile(it.text).literal) },
                    domains = b.domains,
                    senderIds = b.ids.map(normalizeSenderId),
                )
            }
        return Base(asset, families, brands, asset.relationship.notEvidence.map { shipped(it, false, cache) }, cache)
    }

    private fun shipped(
        p: IranPhrase,
        singleWith: Boolean,
        cache: TextCache,
    ) = PackPhrase(
        id = p.id,
        text = p.text,
        section = if (p.section.isEmpty()) PackSection.EMPTY else PackSection.from(p.section, singleWith, cache),
        compiled = cache.intern(p.text, p.regex, p.literal),
    )

    /**
     * The effective pack. [renamed] maps old family names to new ones (`renamed.<old>=<new>` of the PACK file, carried by the
     * asset): rows and switches of an old name move before the merge. Never throws for bad overlay content: such rows are reported.
     */
    fun merge(
        base: Base,
        overlay: IranOverlay,
        renamed: Map<String, String> = base.asset.renamed,
        revision: Long = 0L,
    ): IranPack {
        val dropped = ArrayList<DroppedOverlay>()
        val ignoredSwitches = ArrayList<String>()
        val moved = LinkedHashMap<String, String>()

        fun resolve(name: String): String = renamed[name]?.also { if (it != name) moved[name] = it } ?: name

        val rowsByFamily = overlay.rows.groupBy { resolve(it.family) }
        val switchByFamily = LinkedHashMap<String, FamilySwitchRow>()
        for (s in overlay.switches) switchByFamily[resolve(s.family)] = s
        val known = base.families.map { it.name }.toSet()

        for ((family, rows) in rowsByFamily) {
            if (family in known) continue
            for (r in rows) {
                dropped += DroppedOverlay(family, r.phraseId, r.text, r.action, DroppedOverlay.Reason.FAMILY_GONE)
            }
        }
        val droppedSwitches = switchByFamily.keys.filter { it !in known }

        val families =
            base.families.map { f ->
                val sw = switchByFamily[f.name]
                val rows = rowsByFamily[f.name].orEmpty()
                val withEdits = if (rows.isEmpty()) f.phrases else applyRows(f, rows, dropped, base.cache)
                var enabled = true
                var override: PackOutcome? = null
                if (sw != null) {
                    if (!sw.enabled) {
                        if (OverlayPolicy.switchCheck(f) == null) enabled = false else ignoredSwitches += f.name
                    }
                    val o = PackOutcome.parse(sw.outcomeOverride)
                    if (sw.outcomeOverride != null) {
                        if (OverlayPolicy.outcomeCheck(f, o) ==
                            null
                        ) {
                            override = o
                        } else if (f.name !in ignoredSwitches) {
                            ignoredSwitches += f.name
                        }
                    }
                }
                if (override == null && enabled && withEdits === f.phrases) {
                    f
                } else {
                    PackFamily(f.file, f.kind, f.name, f.header, withEdits, f.weak, enabled, override)
                }
            }
        val a = base.asset
        return IranPack(
            id = a.id,
            version = a.version,
            format = a.format,
            fingerprint = a.fingerprint,
            families = families,
            brands = base.brands,
            linkHostsGeneric = a.linkHostsGeneric.toSet(),
            settings = a.settings,
            relationshipFrom = a.relationship.from,
            relationshipEvidence = a.relationship.evidence,
            notEvidence = base.notEvidence,
            overlayReport = OverlayReport(dropped, droppedSwitches, moved, ignoredSwitches),
            revision = revision,
        )
    }

    private fun applyRows(
        f: PackFamily,
        rows: List<OverlayRow>,
        dropped: MutableList<DroppedOverlay>,
        cache: TextCache,
    ): List<PackPhrase> {
        val byId = f.phrases.associateBy { it.id }
        val shippedTexts = f.phrases.map { it.text }.toSet()
        val disabled = HashSet<String>()
        val outcomes = HashMap<String, PackOutcome?>()
        val added = LinkedHashMap<String, PackPhrase>()

        fun drop(
            r: OverlayRow,
            reason: DroppedOverlay.Reason,
        ) {
            dropped += DroppedOverlay(f.name, r.phraseId, r.text, r.action, reason)
        }
        for (r in rows.sortedWith(compareBy({ it.createdAt }, { it.phraseId }))) {
            if (r.action != OverlayRow.ACTION_ADD && r.action != OverlayRow.ACTION_DISABLE && r.action != OverlayRow.ACTION_OUTCOME) {
                // An action a newer app wrote: neither applied nor dropped, so a downgrade does not eat it.
                continue
            }
            if (OverlayPolicy.check(f, r) != null) {
                drop(r, DroppedOverlay.Reason.NOT_ALLOWED)
                continue
            }
            when (r.action) {
                OverlayRow.ACTION_DISABLE -> {
                    if (r.phraseId in byId) disabled += r.phraseId else drop(r, DroppedOverlay.Reason.TARGET_GONE)
                }

                OverlayRow.ACTION_OUTCOME -> {
                    if (r.phraseId in
                        byId
                    ) {
                        outcomes[r.phraseId] = PackOutcome.parse(r.outcome)
                    } else {
                        drop(r, DroppedOverlay.Reason.TARGET_GONE)
                    }
                }

                else -> {
                    addPhrase(f, r, shippedTexts, added, cache, ::drop)
                }
            }
        }
        val kept =
            f.phrases.mapNotNull { p ->
                if (p.id in disabled) {
                    null
                } else if (outcomes[p.id] != null) {
                    PackPhrase(p.id, p.text, p.section, p.compiled, outcomeOverride = outcomes[p.id])
                } else {
                    p
                }
            }
        return kept + added.values
    }

    private fun addPhrase(
        f: PackFamily,
        r: OverlayRow,
        shippedTexts: Set<String>,
        added: MutableMap<String, PackPhrase>,
        cache: TextCache,
        drop: (OverlayRow, DroppedOverlay.Reason) -> Unit,
    ) {
        val text = OverlayPhrases.canonical(r.text)
        val compiled = text?.let { runCatching { cache.of(it).also { c -> c.compileNow() } }.getOrNull() }
        if (text == null || compiled == null) {
            drop(r, DroppedOverlay.Reason.INVALID)
            return
        }
        if (text in shippedTexts) {
            drop(r, DroppedOverlay.Reason.ALREADY_SHIPPED)
            return
        }
        val id = OverlayPhrases.addedId(text)
        if (id in added) {
            drop(r, DroppedOverlay.Reason.ALREADY_ADDED)
            return
        }
        val outcome = PackOutcome.parse(r.outcome)?.takeIf { f.isBlock && it in f.allowedOutcomes }
        added[id] =
            PackPhrase(
                id,
                text,
                PackSection.from(OverlayPhrases.userSection(f), f.kind == "keywords", cache),
                compiled,
                userAdded = true,
                outcomeOverride = outcome,
            )
    }
}
