package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/** The property tests of rules-port-spec 6.2 on the decider, run over every invented fixture. */
class IranDeciderPropertyTest {
    private val assetText = IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText()
    private val asset = IranPackAsset.parse(assetText)
    private val base = IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }
    private val pack = IranPackMerge.merge(base, IranOverlay.EMPTY)
    private val analyser = IranAnalyser(pack)
    private val fixtures =
        IranDecisionFixtures.parse(IranPackTestSupport.repoFile("testdata/persian/spam/${IranDecisionFixtures.FILE}").readText())

    /** Fixtures the host's earlier steps (0a, 0b, 1) do not decide: the decider's own territory. */
    private val plain = fixtures.filter { it.spamOverride == "NONE" && it.userRule == null }

    private fun severity(o: PackOutcome) =
        o.ordinal.let {
            if (o == PackOutcome.OK) {
                0
            } else if (o == PackOutcome.PROMO) {
                1
            } else {
                2
            }
        }

    private val settingVariants =
        listOf(
            emptyMap(),
            mapOf("state_broadcast" to "OK"),
            mapOf("state_broadcast" to "SPAM"),
            mapOf("footer_number_senders" to "off"),
            mapOf("political_rally_outcome" to "promotions", "charity_appeal_outcome" to "promotions"),
        )

    @Test
    fun aProtectClassAlwaysBeatsEveryBlockFamily() {
        val noise = " نامزد انتخابات آهنگ پیشواز کمک به نیازمندان حراج ویژه بسته اینترنت هفته دفاع مقدس سهام عدالت https://example.com"
        var protectedCount = 0
        for (f in plain) {
            val r = IranDecisionFixtures.run(analyser, pack, f)
            if (r.analysis.protectClass == null) continue
            protectedCount++
            assertThat(r.decision.step).isEqualTo(IranStep.PROTECT)
            assertThat(r.decision.outcome).isEqualTo(PackOutcome.OK)
            val noisy = IranDecisionFixtures.run(analyser, pack, f, body = f.body + noise)
            assertThat(noisy.analysis.protectClass).isNotNull()
            assertThat(noisy.decision.outcome).isEqualTo(PackOutcome.OK)
            assertThat(noisy.decision.step).isEqualTo(IranStep.PROTECT)
            for (s in settingVariants) {
                assertThat(IranDecisionFixtures.run(analyser, pack, f, settings = s).decision.outcome).isEqualTo(PackOutcome.OK)
            }
        }
        assertThat(protectedCount).isAtLeast(40)
    }

    @Test
    fun neverSpamNeverGivesSpam() {
        for (f in fixtures) {
            for (level in listOf("NORMAL", "STRICT", "LENIENT")) {
                for (rel in listOf(false, true)) {
                    val d = IranDecisionFixtures.run(analyser, pack, f, spamOverride = "NEVER", relationship = rel, level = level).decision
                    assertThat(d.outcome).isEqualTo(PackOutcome.OK)
                    assertThat(d.matchedRuleId).isEqualTo("conv:not-spam")
                }
            }
        }
    }

    @Test
    fun alwaysSpamAlwaysGivesSpamAndBeatsUserRules() {
        for (f in fixtures) {
            val d = IranDecisionFixtures.run(analyser, pack, f, spamOverride = "ALWAYS").decision
            assertThat(d.outcome).isEqualTo(PackOutcome.SPAM)
            assertThat(d.matchedRuleId).isEqualTo("conv:spam")
        }
    }

    @Test
    fun aUserRuleBeatsProtectAndEveryFamily() {
        for (f in plain) {
            for (o in PackOutcome.entries) {
                val d = IranDecisionFixtures.run(analyser, pack, f, userRule = IranDecisionFixtures.UserRule("user:r", o.name)).decision
                assertThat(d.outcome).isEqualTo(o)
                assertThat(d.step).isEqualTo(IranStep.USER_RULE)
            }
        }
    }

    /**
     * Relationship never turns PROMO into SPAM or OK into SPAM (rules-port-spec 6.2). The one documented move upwards in
     * rank is OK to PROMO by "a weak cue and a relationship" (step 6, `ir:promo:marketing:weak`): the specification's own rule.
     */
    @Test
    fun relationshipEvidenceNeverMakesTheOutcomeWorse() {
        var better = 0
        var weakMoves = 0
        for (f in plain) {
            for (level in listOf("NORMAL", "STRICT", "LENIENT")) {
                for (s in settingVariants) {
                    val without = IranDecisionFixtures.run(analyser, pack, f, relationship = false, level = level, settings = s).decision
                    val with = IranDecisionFixtures.run(analyser, pack, f, relationship = true, level = level, settings = s).decision
                    if (with.outcome == PackOutcome.SPAM) assertThat(without.outcome).isEqualTo(PackOutcome.SPAM)
                    if (severity(with.outcome) > severity(without.outcome)) {
                        assertThat(without.outcome).isEqualTo(PackOutcome.OK)
                        assertThat(with.matchedRuleId).isEqualTo("ir:promo:marketing:weak")
                        weakMoves++
                    }
                    if (severity(with.outcome) < severity(without.outcome)) better++
                }
            }
        }
        assertThat(better).isGreaterThan(0)
        assertThat(weakMoves).isGreaterThan(0)
    }

    @Test
    fun aLevelOnlyChangesMarketingDecisions() {
        for (f in plain) {
            val normal = IranDecisionFixtures.run(analyser, pack, f, level = "NORMAL").decision
            for (level in listOf("STRICT", "LENIENT")) {
                val other = IranDecisionFixtures.run(analyser, pack, f, level = level).decision
                if (normal.step != IranStep.MARKETING && normal.step != IranStep.NONE) {
                    assertThat(other.outcome).isEqualTo(normal.outcome)
                    assertThat(other.matchedRuleId).isEqualTo(normal.matchedRuleId)
                }
            }
        }
    }

    @Test
    fun addingAProtectPhraseNeverMakesAMessageWorse() {
        for (text in listOf("حراج", "نامزد", "سلام", "تخفیف~", "بسته اینترنت")) {
            val rows = listOf(OverlayRow("service", "x", text, OverlayRow.ACTION_ADD), OverlayRow("bank", "y", text, OverlayRow.ACTION_ADD))
            val withPhrase = IranPackMerge.merge(base, IranOverlay(rows = rows))
            val a2 = IranAnalyser(withPhrase)
            for (f in plain) {
                for (rel in listOf(false, true)) {
                    val before = IranDecisionFixtures.run(analyser, pack, f, relationship = rel).decision
                    val after = IranDecisionFixtures.run(a2, withPhrase, f, relationship = rel).decision
                    assertThat(severity(after.outcome)).isAtMost(severity(before.outcome))
                }
            }
        }
    }

    private fun shuffled(
        p: IranPack,
        rnd: Random,
    ): IranPack {
        val families =
            p.families
                .map { f ->
                    PackFamily(f.file, f.kind, f.name, f.header, f.phrases.shuffled(rnd), f.weak, f.enabled, f.outcomeOverride)
                }.shuffled(rnd)
        return IranPack(
            p.id,
            p.version,
            p.format,
            p.fingerprint,
            families,
            p.brands.shuffled(rnd),
            p.linkHostsGeneric,
            p.settings,
            p.relationshipFrom,
            p.relationshipEvidence,
            p.notEvidence,
            p.overlayReport,
            p.revision,
        )
    }

    @Test
    fun theDecisionIsDeterministicAndIndependentOfPhraseAndFamilyOrder() {
        val rnd = Random(20261130)
        val packs = List(4) { shuffled(pack, rnd) }
        val analysers = packs.map { IranAnalyser(it) }
        for (f in fixtures) {
            for (rel in listOf(false, true)) {
                val ref = IranDecisionFixtures.run(analyser, pack, f, relationship = rel)
                val again = IranDecisionFixtures.run(analyser, pack, f, relationship = rel)
                assertThat(again.decision).isEqualTo(ref.decision)
                for ((i, p) in packs.withIndex()) {
                    val r = IranDecisionFixtures.run(analysers[i], p, f, relationship = rel)
                    assertThat(r.decision.outcome).isEqualTo(ref.decision.outcome)
                    assertThat(r.decision.matchedRuleId).isEqualTo(ref.decision.matchedRuleId)
                    assertThat(r.decision.step).isEqualTo(ref.decision.step)
                    assertThat(r.decision.hits).isEqualTo(ref.decision.hits)
                    assertThat(r.decision.reasons).isEqualTo(ref.decision.reasons)
                    assertThat(
                        r.analysis.families
                            .mapValues { it.value.map { h -> h.phraseId } }
                            .toSortedMap(),
                    ).isEqualTo(
                        ref.analysis.families
                            .mapValues { it.value.map { h -> h.phraseId } }
                            .toSortedMap(),
                    )
                    assertThat(r.analysis.protectClass).isEqualTo(ref.analysis.protectClass)
                    assertThat(
                        r.analysis.brands
                            .map { it.key }
                            .sorted(),
                    ).isEqualTo(
                        ref.analysis.brands
                            .map { it.key }
                            .sorted(),
                    )
                }
            }
        }
    }

    @Test
    fun anyMixOfFixtureTextsDecidesWithoutErrorsAndConsistently() {
        val rnd = Random(7)
        repeat(400) {
            val a = fixtures.random(rnd)
            val b = fixtures.random(rnd)
            val body = if (rnd.nextBoolean()) a.body + "\n" + b.body else b.body + " " + a.body
            val r1 = IranDecisionFixtures.run(analyser, pack, a, body = body)
            val r2 = IranDecisionFixtures.run(analyser, pack, a, body = body)
            assertThat(r1.decision).isEqualTo(r2.decision)
            val d = r1.decision
            assertThat(d.reasons).isNotEmpty()
            if (d.step == IranStep.NONE) assertThat(d.matchedRuleId).isNull() else assertThat(d.matchedRuleId).isNotNull()
            d.matchedRuleId?.let { id ->
                assertThat(id.startsWith("ir:") || id.startsWith("conv:") || id.startsWith("user:")).isTrue()
            }
        }
    }

    @Test
    fun familySwitchesAndOutcomesOfTheUserAreHonoured() {
        val off = IranPackMerge.merge(base, IranOverlay(switches = listOf(FamilySwitchRow("marketing", enabled = false))))
        val f = fixtures.first { it.id == "mkt-01" }
        val r = IranDecisionFixtures.run(IranAnalyser(off), off, f)
        assertThat(r.decision.outcome).isEqualTo(PackOutcome.OK)
        assertThat(r.decision.step).isEqualTo(IranStep.NONE)
        val promo =
            IranPackMerge.merge(
                base,
                IranOverlay(switches = listOf(FamilySwitchRow("marketing", enabled = true, outcomeOverride = "PROMO"))),
            )
        val rp = IranDecisionFixtures.run(IranAnalyser(promo), promo, f)
        assertThat(rp.decision.outcome).isEqualTo(PackOutcome.PROMO)
        assertThat(rp.decision.matchedRuleId).isEqualTo("ir:promo:marketing")
        val spamOffer =
            IranPackMerge.merge(
                base,
                IranOverlay(switches = listOf(FamilySwitchRow("political", enabled = true, outcomeOverride = "PROMO"))),
            )
        val pf = fixtures.first { it.id == "pol-01" }
        val rs = IranDecisionFixtures.run(IranAnalyser(spamOffer), spamOffer, pf)
        assertThat(rs.decision.matchedRuleId).isEqualTo("ir:promo:political")
    }

    @Test
    fun decisionsCarryTheDecidingFamilyStrengthAndHits() {
        val r = IranDecisionFixtures.run(analyser, pack, fixtures.first { it.id == "pol-01" })
        assertThat(r.decision.deciding).isEqualTo("political")
        assertThat(r.decision.strength).isEqualTo(PackStrength.STRONG)
        assertThat(r.decision.hits).isNotEmpty()
        assertThat(r.decision.protectClass).isNull()
        val p = IranDecisionFixtures.run(analyser, pack, fixtures.first { it.id == "pbank-01" })
        assertThat(p.decision.deciding).isEqualTo("bank")
        assertThat(p.decision.protectClass).isEqualTo("bank")
        assertThat(p.decision.hits).isNotEmpty()
        val o = IranDecisionFixtures.run(analyser, pack, fixtures.first { it.id == "ovr-04" })
        assertThat(o.decision.protectClass).isEqualTo("bank")
        assertThat(o.decision.deciding).isNull()
    }
}
