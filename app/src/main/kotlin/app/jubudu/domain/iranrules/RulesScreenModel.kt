package app.jubudu.domain.iranrules

/** How one phrase of a family list stands for this user (rules-port-spec 5.1). */
enum class PhraseState { SHIPPED, DISABLED, YOURS }

data class PhraseRow(
    val id: String,
    val text: String,
    val state: PhraseState,
)

/** One family or protect class on the Persian rules screen. [outcome] is null when a pack setting decides it. */
data class FamilyRow(
    val name: String,
    val isProtect: Boolean,
    val strength: PackStrength?,
    val outcome: PackOutcome?,
    val allowedOutcomes: Set<PackOutcome>,
    val enabled: Boolean,
    val phraseCount: Int,
    val edited: Boolean,
    /** The pack setting key that decides this family's outcome, or null. */
    val settingKey: String?,
)

/** The pack settings rows (spec 5.1 table 4): key, current value and the values the row offers. */
data class PackSettingRow(
    val key: String,
    val value: String,
    val options: List<String>,
)

data class IranRulesState(
    val blockFamilies: List<FamilyRow>,
    val protectClasses: List<FamilyRow>,
    val settings: List<PackSettingRow>,
)

/** Pure builders of the Persian rules screen state, from the effective pack and the user's overlay. */
object RulesScreenModel {
    /** Setting keys shown as rows, with their values (default first, as the spec lists them). */
    val SETTING_OPTIONS: Map<String, List<String>> =
        linkedMapOf(
            "state_broadcast" to listOf("PROMO", "OK", "SPAM"),
            "political_rally_outcome" to listOf("spam", "promotions"),
            "charity_appeal_outcome" to listOf("spam", "promotions"),
            "footer_number_senders" to listOf("on", "off"),
        )

    fun build(
        pack: IranPack,
        overlay: IranOverlay,
        userSettings: Map<String, String>,
    ): IranRulesState {
        val edited = overlay.rows.mapTo(HashSet()) { it.family } + overlay.switches.map { it.family }

        fun row(f: PackFamily) =
            FamilyRow(
                name = f.name,
                isProtect = f.isProtect,
                strength = f.strength,
                outcome = effectiveOutcome(f),
                allowedOutcomes = f.allowedOutcomes,
                enabled = f.enabled,
                phraseCount = f.phrases.size,
                edited = f.name in edited,
                settingKey = f.settingKey,
            )
        val merged = pack.settings + userSettings
        val settings =
            SETTING_OPTIONS.map { (key, options) ->
                PackSettingRow(key, merged[key] ?: options.first(), options)
            }
        return IranRulesState(pack.blockFamilies.map(::row), pack.protectClasses.map(::row), settings)
    }

    /** The outcome the user sees: their override, else what the family header says; null for "decided by a pack setting". */
    fun effectiveOutcome(f: PackFamily): PackOutcome? {
        f.outcomeOverride?.let { return it }
        return when (f.defaultOutcome) {
            "spam" -> PackOutcome.SPAM
            "promo", "marketing" -> PackOutcome.PROMO
            else -> null
        }
    }

    /** The phrase list of one family: shipped (on), shipped but disabled by the user, and the user's own, in that order. */
    fun phrases(
        family: PackFamily,
        overlay: IranOverlay,
    ): List<PhraseRow> {
        val shipped = family.phrases.filter { !it.userAdded }.map { PhraseRow(it.id, it.text, PhraseState.SHIPPED) }
        val disabled =
            overlay.rows
                .filter { it.family == family.name && it.action == OverlayRow.ACTION_DISABLE }
                .map { PhraseRow(it.phraseId, it.text, PhraseState.DISABLED) }
        val yours = family.phrases.filter { it.userAdded }.map { PhraseRow(it.id, it.text, PhraseState.YOURS) }
        return shipped + disabled + yours
    }
}

/** The "test on my messages" preview of a phrase (spec 5.1): how many of the messages it would match. Pure; the caller pages and caps. */
object PhrasePreview {
    const val MAX_SCANNED = 5_000
    const val MAX_EXAMPLES = 3

    class Result(
        val matched: Int,
        val scanned: Int,
        val examples: List<String>,
    )

    /** Null when [phrase] is not a valid phrase (the validation message comes from [OverlayPhrases.validate]). */
    fun compile(phrase: String): CompiledText? = OverlayPhrases.validate(phrase).text?.let(CompiledText::of)

    /** Counts matches message by message; [offer] returns false once [maxScanned] messages were looked at. */
    class Counter(
        compiled: CompiledText,
        private val maxScanned: Int = MAX_SCANNED,
    ) {
        private val pattern = compiled.pattern
        private var matched = 0
        private var scanned = 0
        private val examples = ArrayList<String>()

        fun offer(body: String): Boolean {
            if (scanned >= maxScanned) return false
            scanned++
            if (pattern.matcher(RuleText.of(body)).find()) {
                matched++
                if (examples.size < MAX_EXAMPLES) examples.add(body.take(120))
            }
            return scanned < maxScanned
        }

        fun result() = Result(matched, scanned, examples.toList())
    }

    fun run(
        compiled: CompiledText,
        bodies: Sequence<String>,
        maxScanned: Int = MAX_SCANNED,
    ): Result {
        val counter = Counter(compiled, maxScanned)
        for (b in bodies) if (!counter.offer(b)) break
        return counter.result()
    }
}
