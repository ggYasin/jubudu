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
    /** Outcome override for an [ACTION_OUTCOME] row, or for an added phrase; null = the family's. */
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

/** Phrase ids and the validation of user-added phrases (spec 5.3: same compiler, never raw regex). */
object OverlayPhrases {
    const val MAX_LENGTH = 120

    /** `<first 8 hex digits of SHA-256 of the phrase text>`, as used in shipped ids. */
    fun hash8(text: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return d.take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** The id of an added phrase: it depends on the (canonical) text only, so a duplicate add is the same row. */
    fun addedId(canonicalText: String): String = "add:" + hash8(canonicalText)

    /**
     * The form of a user phrase the pack's own files require (spec 1.3): rule-text normalisation and fold,
     * ASCII letters lower case, trimmed. Returns null when nothing usable is left or the text is invalid
     * (a line break, too long).
     */
    fun canonical(input: String): String? {
        val folded = RuleText.fold(PersianText.normalizeText(input)).trim()
        if (folded.isEmpty() || folded.length > MAX_LENGTH) return null
        if (folded.any { it == '\n' || it == '\r' }) return null
        val sb = StringBuilder(folded.length)
        for (c in folded) sb.append(if (c in 'A'..'Z') c + 32 else c)
        return sb.toString()
    }

    /** The section a user phrase gets (spec 5.3): medium for block families, strength of the family when it has one, none elsewhere. */
    fun userSection(family: PackFamily): Map<String, String> =
        if (family.kind == "block") mapOf("strength" to (family.header["strength"] ?: "medium")) else emptyMap()
}

/**
 * Merge rules of spec 5.3: effective pack = bundled pack + overlay. Pure: no database, no Android.
 */
object IranPackMerge {
    /** The bundled pack converted once: compiled lazily, shared by every merge. */
    class Base(
        val asset: IranPackAsset,
        val families: List<PackFamily>,
        val brands: List<PackBrand>,
        val notEvidence: List<PackPhrase>,
    )

    /** Converts the parsed asset. Sender ids are keyed exactly as `SenderNormalizer.normalize` does ([normalizeSenderId]). */
    fun base(
        asset: IranPackAsset,
        normalizeSenderId: (String) -> String,
    ): Base {
        val families =
            asset.families.map { f ->
                val single = f.kind == "keywords"
                PackFamily(
                    file = f.file,
                    kind = f.kind,
                    name = f.name,
                    header = f.header,
                    phrases = f.phrases.map { shipped(it, single) },
                    weak = f.header["weak"]?.let { PackSection.compileList(it, false) }.orEmpty(),
                )
            }
        val brands =
            asset.brands.map { b ->
                PackBrand(
                    key = b.key,
                    type = b.type,
                    names = b.names.map { CompiledText(it.text, it.regex, PhraseCompiler.compile(it.text).literal) },
                    domains = b.domains,
                    senderIds = b.ids.map(normalizeSenderId),
                )
            }
        return Base(asset, families, brands, asset.relationship.notEvidence.map { shipped(it, false) })
    }

    private fun shipped(
        p: IranPhrase,
        singleWith: Boolean,
    ) = PackPhrase(
        id = p.id,
        text = p.text,
        section = if (p.section.isEmpty()) PackSection.EMPTY else PackSection.from(p.section, singleWith),
        compiled = CompiledText(p.text, p.regex, p.literal),
    )

    /**
     * The effective pack. [renamed] maps old family names to new ones (`renamed.<old>=<new>` of the PACK file): rows and
     * switches of an old name move before the merge. Never throws for bad overlay content: such rows are reported.
     */
    fun merge(
        base: Base,
        overlay: IranOverlay,
        renamed: Map<String, String> = emptyMap(),
        revision: Long = 0L,
    ): IranPack {
        val dropped = ArrayList<DroppedOverlay>()
        val moved = LinkedHashMap<String, String>()

        fun resolve(name: String): String = renamed[name]?.also { if (it != name) moved[name] = it } ?: name

        val rowsByFamily = overlay.rows.groupBy { resolve(it.family) }
        val switchByFamily = LinkedHashMap<String, FamilySwitchRow>()
        for (s in overlay.switches) switchByFamily[resolve(s.family)] = s
        val known = base.families.map { it.name }.toSet()

        for ((family, rows) in rowsByFamily) {
            if (family !in
                known
            ) {
                rows.forEach { dropped += DroppedOverlay(family, it.phraseId, it.text, it.action, DroppedOverlay.Reason.FAMILY_GONE) }
            }
        }
        val droppedSwitches = switchByFamily.keys.filter { it !in known }

        val families =
            base.families.map { f ->
                val sw = switchByFamily[f.name]
                val rows = rowsByFamily[f.name].orEmpty()
                val withEdits = if (rows.isEmpty()) f.phrases else applyRows(f, rows, dropped)
                if (sw == null && withEdits === f.phrases) {
                    f
                } else {
                    PackFamily(
                        file = f.file,
                        kind = f.kind,
                        name = f.name,
                        header = f.header,
                        phrases = withEdits,
                        weak = f.weak,
                        enabled = sw?.enabled ?: true,
                        outcomeOverride = PackOutcome.parse(sw?.outcomeOverride),
                    )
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
            overlayReport = OverlayReport(dropped, droppedSwitches, moved),
            revision = revision,
        )
    }

    private fun applyRows(
        f: PackFamily,
        rows: List<OverlayRow>,
        dropped: MutableList<DroppedOverlay>,
    ): List<PackPhrase> {
        val byId = f.phrases.associateBy { it.id }
        val shippedTexts = f.phrases.map { it.text }.toSet()
        val disabled = HashSet<String>()
        val outcomes = HashMap<String, PackOutcome?>()
        val added = LinkedHashMap<String, PackPhrase>()
        for (r in rows.sortedBy { it.createdAt }) {
            when (r.action) {
                OverlayRow.ACTION_DISABLE -> {
                    if (r.phraseId in
                        byId
                    ) {
                        disabled += r.phraseId
                    } else {
                        dropped +=
                            DroppedOverlay(f.name, r.phraseId, r.text, r.action, DroppedOverlay.Reason.TARGET_GONE)
                    }
                }

                OverlayRow.ACTION_OUTCOME -> {
                    if (r.phraseId in byId) {
                        outcomes[r.phraseId] = PackOutcome.parse(r.outcome)
                    } else {
                        dropped += DroppedOverlay(f.name, r.phraseId, r.text, r.action, DroppedOverlay.Reason.TARGET_GONE)
                    }
                }

                OverlayRow.ACTION_ADD -> {
                    val text = OverlayPhrases.canonical(r.text)
                    val compiled = text?.let { runCatching { CompiledText.of(it).also { c -> c.compileNow() } }.getOrNull() }
                    when {
                        text == null || compiled == null -> {
                            dropped +=
                                DroppedOverlay(f.name, r.phraseId, r.text, r.action, DroppedOverlay.Reason.INVALID)
                        }

                        text in shippedTexts -> {
                            dropped +=
                                DroppedOverlay(f.name, r.phraseId, r.text, r.action, DroppedOverlay.Reason.ALREADY_SHIPPED)
                        }

                        else -> {
                            val id = OverlayPhrases.addedId(text)
                            // Duplicate add (same canonical text under two ids): the first one stays.
                            if (id !in added) {
                                added[id] =
                                    PackPhrase(
                                        id = id,
                                        text = text,
                                        section = PackSection.from(OverlayPhrases.userSection(f), f.kind == "keywords"),
                                        compiled = compiled,
                                        userAdded = true,
                                        outcomeOverride = PackOutcome.parse(r.outcome),
                                    )
                            }
                        }
                    }
                }

                // An action a newer app wrote: neither applied nor dropped, so a downgrade does not eat it.
                else -> {
                    Unit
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
}
