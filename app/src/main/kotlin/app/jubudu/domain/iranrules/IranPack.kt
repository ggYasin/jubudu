package app.jubudu.domain.iranrules

import java.util.regex.Pattern

/**
 * One compiled text of the pack: a phrase, a brand name, or an entry of a `with`, `words` or
 * `weak=` list. The regex SOURCE is known at once; the [pattern] is built on first use
 * (rules-port-spec 3.6: compile lazily or in the background), and [compileNow] forces it.
 */
class CompiledText(
    val text: String,
    val regex: String,
    val literal: String,
) {
    val pattern: Pattern by lazy(LazyThreadSafetyMode.PUBLICATION) { PhraseCompiler.toPattern(regex) }

    fun compileNow(): Pattern = pattern

    override fun toString(): String = "CompiledText($text)"

    companion object {
        fun of(text: String): CompiledText {
            val c = PhraseCompiler.compile(text)
            return CompiledText(text, c.regex, c.literal)
        }
    }
}

/** Strength of a phrase (spec 1.2 `strength`). */
enum class PackStrength {
    STRONG,
    MEDIUM,
    WEAK,
    ;

    companion object {
        fun parse(s: String?): PackStrength? = entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
    }
}

/** The outcome a user may give a family or a phrase (spec 5.1, 5.3). */
enum class PackOutcome {
    SPAM,
    PROMO,
    OK,
    ;

    companion object {
        fun parse(s: String?): PackOutcome? = entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
    }
}

/**
 * The section keys of a phrase (spec 1.2) with the list-valued ones compiled: [with] (codes
 * keywords: one phrase; spam sections: any one of a comma list) and [words] (`needs=not-after`).
 * [raw] keeps every key exactly as the asset holds it.
 */
class PackSection(
    val raw: Map<String, String>,
    val strength: PackStrength?,
    val role: String,
    val needs: String?,
    val reach: Int?,
    val head: Int?,
    val single: String?,
    val with: List<CompiledText>,
    val words: List<CompiledText>,
) {
    companion object {
        val EMPTY = from(emptyMap(), false)

        /** [singleWith] is true for codes keywords, whose `with` is ONE phrase that may not be split on commas. */
        fun from(
            raw: Map<String, String>,
            singleWith: Boolean,
        ): PackSection =
            PackSection(
                raw = raw,
                strength = PackStrength.parse(raw["strength"]),
                role = raw["role"] ?: "cue",
                needs = raw["needs"],
                reach = raw["reach"]?.toIntOrNull(),
                head = raw["head"]?.toIntOrNull(),
                single = raw["single"],
                with = raw["with"]?.let { compileList(it, singleWith) }.orEmpty(),
                words = raw["words"]?.let { compileList(it, false) }.orEmpty(),
            )

        /** Splits a raw list at commas (unless [single]) and compiles each entry; blank entries are dropped. */
        fun compileList(
            raw: String,
            single: Boolean,
        ): List<CompiledText> =
            (if (single) listOf(raw) else raw.split(','))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map(CompiledText::of)
    }
}

/** One effective phrase: shipped or added by the user, with an optional outcome override of the user. */
class PackPhrase(
    val id: String,
    val text: String,
    val section: PackSection,
    val compiled: CompiledText,
    val userAdded: Boolean = false,
    val outcomeOverride: PackOutcome? = null,
) {
    val literal: String get() = compiled.literal
    val pattern: Pattern get() = compiled.pattern
}

/** One effective family: block family, protect class, code list... with the user's switch applied. */
class PackFamily(
    val file: String,
    val kind: String,
    val name: String,
    val header: Map<String, String>,
    val phrases: List<PackPhrase>,
    /** The raw `weak=` keywords of a keywords file, compiled (spec 1.2). */
    val weak: List<CompiledText>,
    /** False when the user switched the family off (`family_switch`). */
    val enabled: Boolean = true,
    val outcomeOverride: PackOutcome? = null,
) {
    /** Default strength of the family's phrases (header `strength`). */
    val strength: PackStrength? = PackStrength.parse(header["strength"])

    /** The shipped default outcome as written in the header: `spam`, `marketing`, `promo`, `setting` or null. */
    val defaultOutcome: String? get() = header["outcome"]

    /** The shipped default of the family's setting, if it has one (`OK`/`PROMO`/`SPAM` or `spam`/`promotions`). */
    val settingKey: String? get() = header["setting"]
}

class PackBrand(
    val key: String,
    val type: String,
    val names: List<CompiledText>,
    val domains: List<String>,
    /** Sender ids keyed exactly as `SenderNormalizer.normalize` keys a real sender. */
    val senderIds: List<String>,
)

/** A row of the overlay the merge dropped or ignored, with the reason (spec 5.3). */
data class DroppedOverlay(
    val family: String,
    val phraseId: String,
    val text: String,
    val action: String,
    val reason: Reason,
) {
    enum class Reason {
        /** The shipped phrase the row refers to no longer exists (removed or its text changed). */
        TARGET_GONE,

        /** An ADD row whose text the pack now ships itself. */
        ALREADY_SHIPPED,

        /** The family no longer exists. */
        FAMILY_GONE,

        /** The added text cannot be used (empty or not compilable). */
        INVALID,
    }
}

/** What the merge of the overlay into a pack revision changed or dropped. */
data class OverlayReport(
    val dropped: List<DroppedOverlay> = emptyList(),
    /** Family switches whose family no longer exists. */
    val droppedSwitches: List<String> = emptyList(),
    /** Overlay rows and switches moved to a new family name (`renamed.<old>=<new>`). */
    val renamedFamilies: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = dropped.isEmpty() && droppedSwitches.isEmpty() && renamedFamilies.isEmpty()
}

/**
 * The effective Iranian pack: the bundled pack plus the user's overlay, immutable
 * (rules-port-spec 3.1). Patterns compile lazily; batch paths reuse one snapshot.
 */
class IranPack(
    val id: String,
    val version: String,
    val format: Int,
    val fingerprint: String,
    val families: List<PackFamily>,
    val brands: List<PackBrand>,
    val linkHostsGeneric: Set<String>,
    val settings: Map<String, String>,
    /** Protect classes whose messages are relationship evidence. */
    val relationshipFrom: List<String>,
    val relationshipEvidence: List<String>,
    /** Opt-out confirmations that never count as evidence. */
    val notEvidence: List<PackPhrase>,
    val overlayReport: OverlayReport = OverlayReport(),
    /** The [app.jubudu.data.rules.RulesRevision] value this snapshot was built at. */
    val revision: Long = 0L,
) {
    private val byName: Map<String, PackFamily> = families.associateBy { it.name }
    private val brandBySenderId: Map<String, PackBrand> =
        buildMap { for (b in brands) for (id in b.senderIds) putIfAbsent(id, b) }

    fun family(name: String): PackFamily? = byName[name]

    fun familiesOfKind(kind: String): List<PackFamily> = families.filter { it.kind == kind }

    /** The block families (spam) in file order. */
    val blockFamilies: List<PackFamily> get() = familiesOfKind("block")

    /** The protect classes in file order. */
    val protectClasses: List<PackFamily> get() = familiesOfKind("protect")

    /** The brand that owns [normalizedSender] (a `SenderNormalizer` key), or null. */
    fun brandForSenderId(normalizedSender: String): PackBrand? = brandBySenderId[normalizedSender]

    /** Every compiled text of the snapshot, for the compile-all tests and for warming up. */
    fun allTexts(): Sequence<CompiledText> =
        sequence {
            for (f in families) {
                for (w in f.weak) yield(w)
                for (p in f.phrases) {
                    yield(p.compiled)
                    yieldAll(p.section.with)
                    yieldAll(p.section.words)
                }
            }
            for (b in brands) yieldAll(b.names)
            for (p in notEvidence) yield(p.compiled)
        }

    /** Forces every pattern to compile (background warm-up). Returns how many were compiled. */
    fun compileAll(): Int {
        var n = 0
        for (t in allTexts()) {
            t.compileNow()
            n++
        }
        return n
    }
}
