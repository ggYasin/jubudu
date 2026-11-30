package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Lead decision on user outcomes: a whole-family outcome applies only when that family decides the message. */
class IranUserOutcomeTest {
    private val base = IranPackMerge.base(IranPackTestSupport.asset) { SenderNormalizer.normalize(it, null) }

    private fun decide(
        body: String,
        sender: String,
        marketing: String?,
        rel: Boolean = false,
        switches: ConversationSwitches = ConversationSwitches.DEFAULT,
    ): IranDecision {
        val pack =
            IranPackMerge.merge(
                base,
                IranOverlay(switches = listOfNotNull(marketing?.let { FamilySwitchRow("marketing", true, it) })),
            )
        val a = IranAnalyser(pack).analyse(body, sender, SenderNormalizer.normalize(sender, null), false)
        return IranDecider.decide(
            a,
            pack,
            relationship = if (rel) RelationshipEvidence.PRESENT else RelationshipEvidence.NONE,
            switches = switches,
        )
    }

    @Test
    fun aSingleWeakWordNeverDecidesBecauseOfAFamilyOutcome() {
        for (o in listOf("SPAM", "PROMO")) {
            val d = decide("رستوران ما امشب باز است", "+989000000001", o)
            assertThat(d.step).isEqualTo(IranStep.NONE)
            assertThat(d.outcome).isEqualTo(PackOutcome.OK)
            assertThat(d.matchedRuleId).isNull()
        }
    }

    @Test
    fun aDecidingResultTakesTheUserOutcome() {
        val spam = decide("حراج ویژه امروز", "30001234", "SPAM", rel = true)
        assertThat(spam.outcome).isEqualTo(PackOutcome.SPAM)
        assertThat(spam.matchedRuleId).isEqualTo("ir:family:marketing")
        val promo = decide("حراج ویژه امروز", "30001234", "PROMO")
        assertThat(promo.outcome).isEqualTo(PackOutcome.PROMO)
        assertThat(promo.matchedRuleId).isEqualTo("ir:promo:marketing")
        val none = decide("حراج ویژه امروز", "30001234", null)
        assertThat(none.matchedRuleId).isEqualTo("ir:family:marketing")
    }

    @Test
    fun neverSpamIsNotDecidedSoTheHostKeepsItsStages() {
        val d = decide("حراج ویژه امروز", "30001234", null, switches = ConversationSwitches(spamOverride = SpamOverride.NEVER))
        assertThat(d.outcome).isEqualTo(PackOutcome.OK)
        assertThat(d.matchedRuleId).isEqualTo("conv:not-spam")
        assertThat(d.decided).isFalse()
        val always = decide("سلام", "30001234", null, switches = ConversationSwitches(spamOverride = SpamOverride.ALWAYS))
        assertThat(always.decided).isTrue()
    }
}
