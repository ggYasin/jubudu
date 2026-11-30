package app.jubudu.domain.model

import app.jubudu.domain.iranrules.IranLevel
import app.jubudu.domain.iranrules.SpamOverride
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ConversationSettingsTest {
    @Test
    fun `never spam and always spam exclude each other`() {
        val never = ConversationSettings().withNeverSpam(true)
        assertThat(never.withAlwaysSpam(true).neverSpam).isFalse()
        assertThat(never.withAlwaysSpam(true).alwaysSpam).isTrue()
        assertThat(never.withAlwaysSpam(true).withNeverSpam(true).alwaysSpam).isFalse()
        assertThat(never.withAlwaysSpam(false).neverSpam).isTrue()
    }

    @Test
    fun `switches map to the decider override and never spam wins a corrupt row`() {
        assertThat(ConversationSettings.NONE.toSwitches().spamOverride).isEqualTo(SpamOverride.NONE)
        assertThat(ConversationSettings(neverSpam = true).toSwitches().spamOverride).isEqualTo(SpamOverride.NEVER)
        assertThat(ConversationSettings(alwaysSpam = true).toSwitches().spamOverride).isEqualTo(SpamOverride.ALWAYS)
        assertThat(ConversationSettings(neverSpam = true, alwaysSpam = true).toSwitches().spamOverride).isEqualTo(SpamOverride.NEVER)
    }

    @Test
    fun `strictness maps to the level and unknown text is normal`() {
        assertThat(ConversationSettings(strictness = "STRICT").toSwitches().level).isEqualTo(IranLevel.STRICT)
        assertThat(ConversationSettings(strictness = "bogus").toSwitches().level).isEqualTo(IranLevel.NORMAL)
    }

    @Test
    fun `default settings are recognised so the row can be deleted`() {
        assertThat(ConversationSettings().isDefault).isTrue()
        assertThat(ConversationSettings(usesCompany = true).isDefault).isFalse()
    }

    @Test
    fun `category behaviours encode only changes and decode over the defaults`() {
        assertThat(CategoryBehaviours.encode(CategoryBehaviours.DEFAULTS)).isEmpty()
        val changed = CategoryBehaviours.DEFAULTS + (Category.SPAM to CategoryBehaviour(CategoryNotify.SILENT, markRead = false))
        val round = CategoryBehaviours.decode(CategoryBehaviours.encode(changed))
        assertThat(CategoryBehaviours.of(round, Category.SPAM)).isEqualTo(CategoryBehaviour(CategoryNotify.SILENT, false))
        assertThat(CategoryBehaviours.of(round, Category.PROMOTIONAL)).isEqualTo(CategoryBehaviour(CategoryNotify.OFF, false))
        assertThat(CategoryBehaviours.of(round, Category.PERSONAL)).isEqualTo(CategoryBehaviour(CategoryNotify.ON, false))
        assertThat(CategoryBehaviours.decode("garbage,SPAM:X:1,SPAM:ON:maybe")).isEqualTo(CategoryBehaviours.DEFAULTS)
    }
}
