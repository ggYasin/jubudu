package app.jubudu.domain.iranrules

import app.jubudu.domain.irfinance.IrFinanceExtractor
import app.jubudu.domain.irfinance.IrFinancePack
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/** One [CompiledText] per distinct regex source: shared by every phrase and list that holds the same text (spec 3.6 memory). */
class TextCache {
    private val map = ConcurrentHashMap<String, CompiledText>()

    fun intern(
        text: String,
        regex: String,
        literal: String,
    ): CompiledText = map.getOrPut(regex) { CompiledText(text, regex, literal) }

    fun of(text: String): CompiledText {
        val c = PhraseCompiler.compile(text)
        return intern(text, c.regex, c.literal)
    }

    val size: Int get() = map.size
}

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
        val EMPTY = from(emptyMap(), false, TextCache())

        /** [singleWith] is true for codes keywords, whose `with` is ONE phrase that may not be split on commas. */
        fun from(
            raw: Map<String, String>,
            singleWith: Boolean,
            cache: TextCache,
        ): PackSection =
            PackSection(
                raw = raw,
                strength = PackStrength.parse(raw["strength"]),
                role = raw["role"] ?: "cue",
                needs = raw["needs"],
                reach = raw["reach"]?.toIntOrNull(),
                head = raw["head"]?.toIntOrNull(),
                single = raw["single"],
                with = raw["with"]?.let { compileList(it, singleWith, cache) }.orEmpty(),
                words = raw["words"]?.let { compileList(it, false, cache) }.orEmpty(),
            )

        /** Splits a raw list at commas (unless [single]) and compiles each entry; blank entries are dropped. */
        fun compileList(
            raw: String,
            single: Boolean,
            cache: TextCache,
        ): List<CompiledText> =
            (if (single) listOf(raw) else raw.split(','))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map(cache::of)
    }
}

/** One effective phrase: shipped or added by the user. A phrase has no outcome of its own: it takes its family's. */
class PackPhrase(
    val id: String,
    val text: String,
    val section: PackSection,
    val compiled: CompiledText,
    val userAdded: Boolean = false,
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

    /** Protect classes are not switchable and not removable: users may only ADD phrases (spec 5.1). */
    val isProtect: Boolean get() = kind == "protect"

    /** Only block families take a switch, a phrase edit or an outcome (spec 5.1, 5.3). */
    val isBlock: Boolean get() = kind == "block"

    /** The outcomes a user may give this family or one of its phrases: a strong `spam` family decides SPAM or PROMO only. */
    val allowedOutcomes: Set<PackOutcome>
        get() =
            when {
                !isBlock -> emptySet()
                header["outcome"] == "spam" -> setOf(PackOutcome.SPAM, PackOutcome.PROMO)
                else -> PackOutcome.entries.toSet()
            }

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

        /** The added text cannot be used (empty, too risky or not compilable). */
        INVALID,

        /** The edit is not allowed on this family (protect classes: only ADD; outcomes only on block families, only allowed ones). */
        NOT_ALLOWED,

        /** An ADD row whose canonical text another ADD row already holds. */
        ALREADY_ADDED,
        ;

        /**
         * Whether the loader may delete such a row (spec 5.3: edits of shipped phrases that vanished, redundant adds). Rows of the
         * user's own phrases are never deleted automatically: they stay as inactive problems.
         */
        val deletable: Boolean get() = this == TARGET_GONE || this == ALREADY_SHIPPED
    }
}

/** What the merge of the overlay into a pack revision changed or dropped. */
data class OverlayReport(
    val dropped: List<DroppedOverlay> = emptyList(),
    /** Family switches whose family no longer exists. */
    val droppedSwitches: List<String> = emptyList(),
    /** Overlay rows and switches moved to a new family name (`renamed.<old>=<new>`). */
    val renamedFamilies: Map<String, String> = emptyMap(),
    /** Switches ignored because the family is not switchable or the outcome is not allowed. */
    val ignoredSwitches: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = dropped.isEmpty() && droppedSwitches.isEmpty() && renamedFamilies.isEmpty() && ignoredSwitches.isEmpty()

    /** Inactive rows that stay in the table and are reported on every load (stable list for the rules screen). */
    val problems: List<DroppedOverlay> get() = dropped.filter { !it.reason.deletable }

    /** Rows the loader deletes (spec 5.3). */
    val deletable: List<DroppedOverlay> get() = dropped.filter { it.reason.deletable }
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
    /** The parsed asset the code extractor reads its lists from; null for hand-built packs (no code extraction). */
    private val codeAsset: IranPackAsset? = null,
) {
    /** The verification-code extractor of this pack (spec 2.3), built on first use; null when the pack carries no asset. */
    val codeExtractor: CodeExtractor? by lazy(LazyThreadSafetyMode.PUBLICATION) { codeAsset?.let { IranCodeExtractor(it) } }

    /** The Iranian finance extractor (finance-port-spec 4.3), built on first use; null when the pack carries no asset. */
    val financeExtractor: IrFinanceExtractor? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val asset = codeAsset
        val finance = asset?.finance
        if (asset == null || finance == null || (finance.banks.isEmpty() && finance.generic.debit.isEmpty())) {
            null
        } else {
            IrFinanceExtractor(IrFinancePack.from(asset), codeExtractor)
        }
    }

    private val byName: Map<String, PackFamily> = families.associateBy { it.name }
    private val brandBySenderId: Map<String, PackBrand> =
        buildMap { for (b in brands) for (id in b.senderIds) putIfAbsent(id, b) }

    private val brandByDomain: Map<String, PackBrand> =
        buildMap { for (b in brands) for (d in b.domains) putIfAbsent(d.lowercase(), b) }

    fun family(name: String): PackFamily? = byName[name]

    /**
     * The brand that owns the link host [host] (a host or URL; case and `www.` do not matter): the host itself or any parent
     * domain down to two labels is looked up (suffix match on the registered domain), so `pay.bpi.ir` finds `bpi.ir`.
     */
    fun brandForDomain(host: String): PackBrand? {
        var h =
            host
                .trim()
                .lowercase()
                .substringAfter("://")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
        h = h.substringAfterLast('@').substringBefore(':').trimEnd('.')
        val labels = h.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return null
        for (i in 0..labels.size - 2) brandByDomain[labels.drop(i).joinToString(".")]?.let { return it }
        return null
    }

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
