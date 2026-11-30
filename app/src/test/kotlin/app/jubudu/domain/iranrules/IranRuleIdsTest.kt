package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IranRuleIdsTest {
    private val renamed = mapOf("old-offer" to "operator-offer", "a" to "b", "b" to "c", "x" to "y", "y" to "x")

    @Test
    fun renamedFamilyKeepsPrefixAndDetail() {
        assertThat(IranRuleIds.resolve("ir:promo:old-offer", renamed)).isEqualTo("ir:promo:operator-offer")
        assertThat(IranRuleIds.resolve("ir:family:old-offer:campaign", renamed)).isEqualTo("ir:family:operator-offer:campaign")
        assertThat(IranRuleIds.resolve("ir:protect:a", renamed)).isEqualTo("ir:protect:c")
    }

    @Test
    fun otherIdsAndCyclesComeBackUnchangedOrStop() {
        assertThat(IranRuleIds.resolve("user:old-offer", renamed)).isEqualTo("user:old-offer")
        assertThat(IranRuleIds.resolve("conv:spam", renamed)).isEqualTo("conv:spam")
        assertThat(IranRuleIds.resolve("@scam", renamed)).isEqualTo("@scam")
        assertThat(IranRuleIds.resolve("ir:family:marketing", renamed)).isEqualTo("ir:family:marketing")
        assertThat(IranRuleIds.resolve(null, renamed)).isNull()
        assertThat(IranRuleIds.resolve("ir:family:old-offer", emptyMap())).isEqualTo("ir:family:old-offer")
        assertThat(IranRuleIds.resolve("ir:ok:x", renamed)).startsWith("ir:ok:")
    }
}
