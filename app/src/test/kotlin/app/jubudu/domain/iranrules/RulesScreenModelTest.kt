package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RulesScreenModelTest {
    private val base = IranPackMerge.base(IranPackTestSupport.asset) { SenderNormalizer.normalize(it, null) }
    private val marketing: PackFamily = base.families.first { it.name == "marketing" }
    private val first: PackPhrase = marketing.phrases[0]

    private fun merged(overlay: IranOverlay) = IranPackMerge.merge(base, overlay)

    @Test
    fun listsBlockFamiliesAndProtectClassesSeparately() {
        val s = RulesScreenModel.build(merged(IranOverlay.EMPTY), IranOverlay.EMPTY, emptyMap())
        assertThat(s.blockFamilies.map { it.name }).contains("marketing")
        assertThat(s.protectClasses.map { it.name }).contains("bank")
        assertThat(s.protectClasses.all { it.isProtect }).isTrue()
        assertThat(s.settings.map { it.key }).containsExactlyElementsIn(RulesScreenModel.SETTING_OPTIONS.keys).inOrder()
    }

    @Test
    fun switchAndOutcomeShowTheUsersChoice() {
        val overlay = IranOverlay(switches = listOf(FamilySwitchRow("marketing", false, "SPAM")))
        val row = RulesScreenModel.build(merged(overlay), overlay, emptyMap()).blockFamilies.first { it.name == "marketing" }
        assertThat(row.enabled).isFalse()
        assertThat(row.outcome).isEqualTo(PackOutcome.SPAM)
        assertThat(row.edited).isTrue()
    }

    @Test
    fun settingsTakeUserValueOverPackDefault() {
        val s = RulesScreenModel.build(merged(IranOverlay.EMPTY), IranOverlay.EMPTY, mapOf("state_broadcast" to "OK"))
        assertThat(s.settings.first { it.key == "state_broadcast" }.value).isEqualTo("OK")
        assertThat(s.settings.first { it.key == "footer_number_senders" }.value).isEqualTo("on")
    }

    @Test
    fun phraseListHasShippedDisabledAndYours() {
        val overlay =
            IranOverlay(
                rows =
                    listOf(
                        OverlayRow("marketing", first.id, first.text, OverlayRow.ACTION_DISABLE),
                        OverlayRow("marketing", OverlayPhrases.addedId("foo bar sale"), "foo bar sale", OverlayRow.ACTION_ADD),
                    ),
            )
        val rows = RulesScreenModel.phrases(merged(overlay).family("marketing")!!, overlay)
        assertThat(rows.count { it.state == PhraseState.SHIPPED }).isEqualTo(marketing.phrases.size - 1)
        assertThat(rows.filter { it.state == PhraseState.DISABLED }.map { it.id }).containsExactly(first.id)
        assertThat(rows.filter { it.state == PhraseState.YOURS }.map { it.text }).containsExactly("foo bar sale")
        assertThat(rows.last().state).isEqualTo(PhraseState.YOURS)
    }

    @Test
    fun previewCountsMatchesAndCapsTheScan() {
        val compiled = PhrasePreview.compile("big sale")!!
        val bodies = sequenceOf("Big  SALE today", "hello", "no match", "another big sale", "big sale again")
        val all = PhrasePreview.run(compiled, bodies)
        assertThat(all.matched).isEqualTo(3)
        assertThat(all.scanned).isEqualTo(5)
        assertThat(all.examples).hasSize(PhrasePreview.MAX_EXAMPLES)
        val capped = PhrasePreview.run(compiled, bodies, maxScanned = 2)
        assertThat(capped.scanned).isEqualTo(2)
        assertThat(capped.matched).isEqualTo(1)
    }

    @Test
    fun previewRejectsAnInvalidPhrase() {
        assertThat(PhrasePreview.compile("a|b")).isNull()
        assertThat(PhrasePreview.compile("")).isNull()
    }
}
