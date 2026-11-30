package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RuleExplanationTest {
    private fun why(
        id: String?,
        manual: Boolean = false,
        renamed: Map<String, String> = emptyMap(),
    ) = RuleExplanation.of(id, manual, renamed)

    @Test
    fun manualChoiceWinsOverAnyRule() {
        assertThat(why("ir:family:scam", manual = true)).isEqualTo(WhyReason.ManualChoice)
    }

    @Test
    fun conversationAndUserIds() {
        assertThat(why("conv:spam")).isEqualTo(WhyReason.ConversationSpam)
        assertThat(why("conv:not-spam")).isEqualTo(WhyReason.ConversationNotSpam)
        assertThat(why("user:abc")).isEqualTo(WhyReason.UserRule("abc"))
    }

    @Test
    fun familyAndPromoIdsKeepTheirVariant() {
        assertThat(why("ir:family:scam")).isEqualTo(WhyReason.Family("scam", PackOutcome.SPAM, null))
        assertThat(why("ir:family:political:campaign")).isEqualTo(WhyReason.Family("political", PackOutcome.SPAM, "campaign"))
        assertThat(why("ir:promo:marketing:weak")).isEqualTo(WhyReason.Family("marketing", PackOutcome.PROMO, "weak"))
    }

    @Test
    fun protectIds() {
        assertThat(why("ir:protect:bank")).isEqualTo(WhyReason.Protected("bank"))
        assertThat(why("ir:ok:service")).isEqualTo(WhyReason.Protected("service"))
    }

    @Test
    fun renamedFamilyIsMappedToTheCurrentName() {
        assertThat(why("ir:family:old", renamed = mapOf("old" to "new")))
            .isEqualTo(WhyReason.Family("new", PackOutcome.SPAM, null))
    }

    @Test
    fun stagesOtherAndEmptyIds() {
        assertThat(why("@directory")).isEqualTo(WhyReason.Stage("@directory"))
        assertThat(why("bundled-rule-7")).isEqualTo(WhyReason.OtherRule("bundled-rule-7"))
        assertThat(why(null)).isEqualTo(WhyReason.NoRule)
        assertThat(why("")).isEqualTo(WhyReason.NoRule)
        assertThat(why("ir:family:")).isEqualTo(WhyReason.OtherRule("ir:family:"))
    }

    @Test
    fun familyOfNamesOnlyFamiliesAndClasses() {
        assertThat(RuleExplanation.familyOf(WhyReason.Family("scam", PackOutcome.SPAM, null))).isEqualTo("scam")
        assertThat(RuleExplanation.familyOf(WhyReason.Protected("bank"))).isEqualTo("bank")
        assertThat(RuleExplanation.familyOf(WhyReason.ManualChoice)).isNull()
    }
}
