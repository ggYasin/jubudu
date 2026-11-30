package app.jubudu.domain.iranrules

/**
 * Relationship evidence for one message, as the caller's store answers it (rules-port-spec 2.4, 3.4): the store is asked for
 * [IranAnalysis.relationshipKeys] and answers with this plain value. A later work order builds the store; the decider only reads it.
 */
data class RelationshipEvidence(
    val present: Boolean,
    /** `s`, `b:<brand key>`, `d:<domain>` or `reply`; informational. */
    val via: String? = null,
    /** The timestamp of the first evidence; informational. */
    val since: Long? = null,
) {
    companion object {
        val NONE = RelationshipEvidence(present = false)
        val PRESENT = RelationshipEvidence(present = true, via = "s")
    }
}

/** The per-conversation spam switch (spec 5.2). */
enum class SpamOverride { NONE, NEVER, ALWAYS }

/** The per-conversation strictness level (spec 2.5.3 step 6; wired, not shown in the UI). */
enum class IranLevel { NORMAL, STRICT, LENIENT }

/** The per-conversation switches the decider reads. The `never retrieve codes` switch acts before the analysis (the caller passes no code). */
data class ConversationSwitches(
    val spamOverride: SpamOverride = SpamOverride.NONE,
    val level: IranLevel = IranLevel.NORMAL,
) {
    companion object {
        val DEFAULT = ConversationSwitches()
    }
}

/** The verdict of the user's own rules (step 1), found by the host's rule engine; [ruleId] already has the `user:` prefix. */
data class UserRuleVerdict(
    val ruleId: String,
    val outcome: PackOutcome,
)

/**
 * The owner settings (spec 5.1) as the decider reads them: key to value, over the pack's defaults. Unknown or invalid values
 * fall back to the default of the key (the family header's `default`, then the pack's `settings.txt`).
 */
class IranSettings(
    private val values: Map<String, String>,
) {
    /** `state_broadcast`-style outcome setting: `PROMO`, `OK` or `SPAM`. */
    fun outcome(
        key: String,
        default: PackOutcome,
    ): PackOutcome = PackOutcome.parse(values[key]?.trim()) ?: default

    /** `political_rally_outcome`-style setting: true when it is `promotions`. */
    fun isPromotions(key: String): Boolean = values[key]?.trim()?.lowercase() == "promotions"

    /** `footer_number_senders`: `on` (default) or `off`. */
    val footerNumberSenders: Boolean get() = values["footer_number_senders"]?.trim()?.lowercase() != "off"

    fun value(key: String): String? = values[key]

    companion object {
        /** The pack's default values overlaid with the user's [overrides]. */
        fun of(
            pack: IranPack,
            overrides: Map<String, String> = emptyMap(),
        ): IranSettings = IranSettings(pack.settings + overrides)
    }
}

/** The deciding step (spec 2.5.3 numbering in [spec]). */
enum class IranStep(
    val spec: String,
) {
    USER_RULE("1"),
    CONVERSATION("0b"),
    PROTECT("2"),
    STRONG_FAMILY("3"),
    STATE_BROADCAST("4"),
    OPERATOR_OFFER("5"),
    MARKETING("6"),

    /** Step 7: nothing decided; the host's existing stages decide the category. */
    NONE("7"),
}

/** One line of the explanation, in the order the decider took it. [code] is machine readable, [detail] free text for tests and logs. */
data class IranReason(
    val code: String,
    val detail: String? = null,
)

/**
 * The result of [IranDecider.decide]. [matchedRuleId] is what the host stores (null at step 7): `user:<rule id>`, `conv:spam`,
 * `conv:not-spam`, `ir:protect:<class>`, `ir:family:<name>` (SPAM), `ir:family:<name>:campaign`, `ir:promo:<name>`,
 * `ir:promo:marketing:marker`, `ir:promo:marketing:weak`, `ir:ok:<name>` (see docs/adding-rules.md).
 */
data class IranDecision(
    val outcome: PackOutcome,
    val step: IranStep,
    val matchedRuleId: String?,
    /** The family or protect class that decided (its name), or null for overrides and step 7. */
    val deciding: String?,
    /** The strongest strength among the deciding hits, null for protect classes, overrides and step 7. */
    val strength: PackStrength?,
    /** The phrases that fired in the deciding family or class. */
    val hits: List<PhraseHit>,
    /** The protect class the analysis found, whatever decided (the host maps it to a category, spec 3.1 and 4.4). */
    val protectClass: String?,
    val reasons: List<IranReason>,
) {
    /**
     * False at step 7 and for "never spam" (step 0b, `conv:not-spam`): both give OK and the host's existing stages decide the
     * category (a protect class found by the analysis is in [protectClass]).
     */
    val decided: Boolean get() = step != IranStep.NONE && matchedRuleId != "conv:not-spam"
}

/**
 * The decision procedure of rules-port-spec 2.5.3 (steps 0b, 1 as an input, 2 to 7), in the precedence of 3.2: per-conversation
 * switch, user rules, protect classes, strong families, state broadcast, operator offers, marketing. The first step that decides
 * wins; settings change an outcome inside a step, never the order. Pure: no pack lookups beyond the family headers.
 *
 * Ambiguities of the spec and the readings taken are listed in docs/adding-rules.md.
 */
object IranDecider {
    /** Spec table 1.1 order for naming the family that decided when several strong families fired. */
    private val STRONG_ORDER = listOf("political", "charity-religious", "vas", "scam", "gambling")

    fun decide(
        analysis: IranAnalysis,
        pack: IranPack,
        settings: IranSettings = IranSettings.of(pack),
        relationship: RelationshipEvidence = RelationshipEvidence.NONE,
        switches: ConversationSwitches = ConversationSwitches.DEFAULT,
        userRule: UserRuleVerdict? = null,
    ): IranDecision {
        val reasons = ArrayList<IranReason>()

        fun result(
            outcome: PackOutcome,
            step: IranStep,
            id: String?,
            deciding: String?,
            hits: List<PhraseHit>,
        ) = IranDecision(
            outcome = outcome,
            step = step,
            matchedRuleId = id,
            deciding = deciding,
            strength = if (step == IranStep.PROTECT) null else hits.minByOrNull { it.strength.ordinal }?.strength,
            hits = hits,
            protectClass = analysis.protectClass,
            reasons = reasons,
        )

        // Step 0b: the per-conversation switch.
        when (switches.spamOverride) {
            SpamOverride.NEVER -> {
                reasons.add(IranReason("conversation:never-spam"))
                return result(PackOutcome.OK, IranStep.CONVERSATION, "conv:not-spam", null, emptyList())
            }

            SpamOverride.ALWAYS -> {
                reasons.add(IranReason("conversation:always-spam"))
                return result(PackOutcome.SPAM, IranStep.CONVERSATION, "conv:spam", null, emptyList())
            }

            SpamOverride.NONE -> {
                Unit
            }
        }
        // Step 1: the user's own rules.
        if (userRule != null) {
            reasons.add(IranReason("user-rule", userRule.ruleId))
            return result(userRule.outcome, IranStep.USER_RULE, userRule.ruleId, null, emptyList())
        }
        // Step 2: protect classes.
        analysis.protectClass?.let { cls ->
            reasons.add(IranReason("protect", cls))
            return result(PackOutcome.OK, IranStep.PROTECT, "ir:protect:$cls", cls, analysis.protectHits)
        }

        val fired = analysis.families.keys.mapNotNull { pack.family(it) }

        // Step 3: strong families.
        val strong = fired.filter { it.defaultOutcome == "spam" }.sortedWith(compareBy({ strongRank(it.name) }, { it.name }))
        if (strong.isNotEmpty()) {
            val (switched, plain) = strong.partition { f -> isSwitched(f, settings) }
            val firstPlain = plain.firstOrNull()
            val firstPromo = switched.firstOrNull()
            if (firstPlain != null) {
                reasons.add(IranReason("strong-family", firstPlain.name))
                return result(
                    PackOutcome.SPAM,
                    IranStep.STRONG_FAMILY,
                    "ir:family:${firstPlain.name}",
                    firstPlain.name,
                    analysis.families.getValue(firstPlain.name),
                )
            }
            if (firstPromo != null) {
                reasons.add(IranReason("strong-family-switched", firstPromo.name))
                return result(
                    PackOutcome.PROMO,
                    IranStep.STRONG_FAMILY,
                    "ir:promo:${firstPromo.name}",
                    firstPromo.name,
                    analysis.families.getValue(firstPromo.name),
                )
            }
        }

        // Step 4: state broadcast (outcome=setting).
        for (f in fired.filter { it.defaultOutcome == "setting" }.sortedBy { it.name }) {
            val hits = analysis.families.getValue(f.name)
            if (hits.none { it.role == "cue" }) continue
            if (f.header["escalate"] == "spam" && hits.any { it.role == "act" }) {
                reasons.add(IranReason("state-broadcast-campaign", f.name))
                return result(PackOutcome.SPAM, IranStep.STATE_BROADCAST, "ir:family:${f.name}:campaign", f.name, hits)
            }
            val default = PackOutcome.parse(f.header["default"]) ?: PackOutcome.PROMO
            val o = f.outcomeOverride ?: f.settingKey?.let { settings.outcome(it, default) } ?: default
            reasons.add(IranReason("state-broadcast", "${f.name}=${o.name}"))
            val id =
                when (o) {
                    PackOutcome.SPAM -> "ir:family:${f.name}"
                    PackOutcome.PROMO -> "ir:promo:${f.name}"
                    PackOutcome.OK -> "ir:ok:${f.name}"
                }
            return result(o, IranStep.STATE_BROADCAST, id, f.name, hits)
        }

        // Step 5: operator offers (always Promotions).
        fired.filter { it.defaultOutcome == "promo" }.minByOrNull { it.name }?.let { f ->
            reasons.add(IranReason("operator-offer", f.name))
            val spam = f.outcomeOverride == PackOutcome.SPAM
            return result(
                if (spam) PackOutcome.SPAM else PackOutcome.PROMO,
                IranStep.OPERATOR_OFFER,
                (if (spam) "ir:family:" else "ir:promo:") + f.name,
                f.name,
                analysis.families.getValue(f.name),
            )
        }

        // Step 6: marketing.
        val marketing = fired.filter { it.defaultOutcome == "marketing" }.sortedBy { it.name }
        if (marketing.isNotEmpty()) {
            val name = marketing.first().name
            val hits = marketing.flatMap { analysis.families.getValue(it.name) }
            val cue = hits.filter { it.role == "cue" }
            val med = cue.count { it.strength != PackStrength.WEAK }
            val weak = cue.count { it.strength == PackStrength.WEAK }
            val marker = hits.any { it.role == "marker" }
            val struct = hits.any { it.isStructural }
            val level = switches.level
            // A user's outcome for the whole family replaces the outcome of a DECIDING result only (decided, marker-only,
            // weak with relationship); a message whose cues do not decide stays at step 7 (it hides nothing more than the pack).
            val userOutcome = marketing.firstOrNull { it.outcomeOverride != null }?.outcomeOverride

            fun deciding(
                normal: PackOutcome,
                normalId: String,
            ): IranDecision {
                val o = userOutcome ?: return result(normal, IranStep.MARKETING, normalId, name, hits)
                reasons.add(IranReason("user-outcome", o.name))
                return result(o, IranStep.MARKETING, (if (o == PackOutcome.SPAM) "ir:family:" else "ir:promo:") + name, name, hits)
            }
            var decided =
                if (level == IranLevel.STRICT) {
                    med > 0 || weak > 0 || marker || (struct && (weak > 0 || marker))
                } else {
                    med >= 1 || weak >= 2 || (weak >= 1 && (marker || struct))
                }
            reasons.add(IranReason("marketing-cues", "med=$med weak=$weak marker=$marker struct=$struct level=$level"))
            if (!decided && marker && weak == 0 && med == 0 && settings.footerNumberSenders && analysis.senderType.isPlainNumber) {
                decided = true
                reasons.add(IranReason("marketing-footer-number-sender", analysis.senderType.key))
            }
            if (decided) {
                if (level == IranLevel.LENIENT) {
                    reasons.add(IranReason("relationship-ignored", "lenient"))
                    return deciding(PackOutcome.PROMO, "ir:promo:$name")
                }
                return if (relationship.present) {
                    reasons.add(IranReason("relationship", relationship.via))
                    deciding(PackOutcome.PROMO, "ir:promo:$name")
                } else {
                    reasons.add(IranReason("no-relationship"))
                    deciding(PackOutcome.SPAM, "ir:family:$name")
                }
            }
            if (marker) {
                reasons.add(IranReason("marker-only"))
                return deciding(PackOutcome.PROMO, "ir:promo:$name:marker")
            }
            if (weak > 0 && relationship.present) {
                reasons.add(IranReason("weak-with-relationship", relationship.via))
                return deciding(PackOutcome.PROMO, "ir:promo:$name:weak")
            }
            reasons.add(IranReason("marketing-not-enough"))
        }

        // Step 7: nothing decided.
        reasons.add(IranReason("nothing-decided"))
        return result(PackOutcome.OK, IranStep.NONE, null, null, emptyList())
    }

    /** A strong family is switched to Promotions by its user setting, or by the user's outcome for the whole family (which wins). */
    private fun isSwitched(
        f: PackFamily,
        settings: IranSettings,
    ): Boolean =
        when (f.outcomeOverride) {
            PackOutcome.PROMO -> true
            PackOutcome.SPAM -> false
            else -> f.settingKey?.let { settings.isPromotions(it) } == true
        }

    private fun strongRank(name: String): Int = STRONG_ORDER.indexOf(name).let { if (it < 0) STRONG_ORDER.size else it }
}
