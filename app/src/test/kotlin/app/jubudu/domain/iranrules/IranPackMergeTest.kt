package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Merge rules of rules-port-spec 5.3 on the real asset. */
class IranPackMergeTest {
    private val base = IranPackMerge.base(IranPackTestSupport.asset) { SenderNormalizer.normalize(it, null) }
    private val shipped: PackFamily = base.families.first { it.name == "marketing" }
    private val first: PackPhrase = shipped.phrases[0]
    private val second: PackPhrase = shipped.phrases[1]

    private fun merge(
        rows: List<OverlayRow> = emptyList(),
        switches: List<FamilySwitchRow> = emptyList(),
        renamed: Map<String, String> = emptyMap(),
    ) = IranPackMerge.merge(base, IranOverlay(rows, switches), renamed)

    private fun add(
        text: String,
        outcome: String? = null,
        id: String = OverlayPhrases.addedId(OverlayPhrases.canonical(text)!!),
        family: String = "marketing",
    ) = OverlayRow(family, id, text, OverlayRow.ACTION_ADD, 1L, outcome)

    @Test
    fun emptyOverlayChangesNothing() {
        val pack = merge()
        assertThat(pack.family("marketing")).isSameInstanceAs(shipped)
        assertThat(pack.overlayReport.isEmpty).isTrue()
    }

    @Test
    fun disableRemovesOnlyThatPhrase() {
        val pack = merge(listOf(OverlayRow("marketing", first.id, first.text, OverlayRow.ACTION_DISABLE)))
        val ids = pack.family("marketing")!!.phrases.map { it.id }
        assertThat(ids).doesNotContain(first.id)
        assertThat(ids).hasSize(shipped.phrases.size - 1)
        assertThat(ids).contains(second.id)
    }

    @Test
    fun addAppendsAPhraseWithTheFamilysUserSection() {
        val pack = merge(listOf(add("Foo Bar Sale")))
        val added = pack.family("marketing")!!.phrases.last()
        assertThat(added.userAdded).isTrue()
        assertThat(added.text).isEqualTo("foo bar sale")
        assertThat(added.section.strength).isEqualTo(PackStrength.MEDIUM)
        assertThat(added.pattern.matcher("xx FOO  bar SALE yy").find()).isTrue()
        val political = merge(listOf(add("zzz rally", family = "political"))).family("political")!!.phrases.last()
        assertThat(political.section.strength).isEqualTo(PackStrength.STRONG)
        val protect = merge(listOf(add("zzz receipt", family = "bank"))).family("bank")!!.phrases.last()
        assertThat(protect.section.raw).isEmpty()
    }

    @Test
    fun outcomeChangeOfAShippedAndOfAnAddedPhrase() {
        val pack =
            merge(
                listOf(
                    OverlayRow("marketing", second.id, second.text, OverlayRow.ACTION_OUTCOME, outcome = "SPAM"),
                    add("another one", outcome = "promo"),
                ),
            )
        val phrases = pack.family("marketing")!!.phrases
        assertThat(phrases.first { it.id == second.id }.outcomeOverride).isEqualTo(PackOutcome.SPAM)
        assertThat(phrases.first { it.id == first.id }.outcomeOverride).isNull()
        assertThat(phrases.last().outcomeOverride).isEqualTo(PackOutcome.PROMO)
    }

    @Test
    fun vanishedTargetIsDroppedAndReported() {
        val rows =
            listOf(
                OverlayRow("marketing", "marketing:deadbeef", "gone phrase", OverlayRow.ACTION_DISABLE),
                OverlayRow("marketing", "marketing:cafebabe", "gone too", OverlayRow.ACTION_OUTCOME, outcome = "SPAM"),
                OverlayRow("nosuchfamily", "x:1", "orphan", OverlayRow.ACTION_DISABLE),
            )
        val pack = merge(rows)
        assertThat(pack.family("marketing")!!.phrases).hasSize(shipped.phrases.size)
        val reasons = pack.overlayReport.dropped.associate { it.phraseId to it.reason }
        assertThat(reasons["marketing:deadbeef"]).isEqualTo(DroppedOverlay.Reason.TARGET_GONE)
        assertThat(reasons["marketing:cafebabe"]).isEqualTo(DroppedOverlay.Reason.TARGET_GONE)
        assertThat(reasons["x:1"]).isEqualTo(DroppedOverlay.Reason.FAMILY_GONE)
    }

    @Test
    fun duplicateAddIsOnePhraseAndAnAddOfAShippedTextIsRedundant() {
        val twice = add("dup phrase", id = "add:11111111")
        val again = add("DUP  phrase".replace("  ", " "), id = "add:22222222")
        val pack = merge(listOf(twice, again, add(first.text)))
        val added = pack.family("marketing")!!.phrases.filter { it.userAdded }
        assertThat(added.map { it.text }).containsExactly("dup phrase")
        assertThat(pack.family("marketing")!!.phrases.count { it.text == first.text }).isEqualTo(1)
        assertThat(
            pack.overlayReport.dropped
                .single()
                .reason,
        ).isEqualTo(DroppedOverlay.Reason.ALREADY_SHIPPED)
    }

    @Test
    fun unusableAddIsReportedAndUnknownActionsAreLeftAlone() {
        val rows =
            listOf(
                OverlayRow("marketing", "add:00000000", "   ", OverlayRow.ACTION_ADD),
                OverlayRow("marketing", "future:1", "t", "FROBNICATE"),
            )
        val pack = merge(rows)
        assertThat(pack.overlayReport.dropped.map { it.reason }).containsExactly(DroppedOverlay.Reason.INVALID)
    }

    @Test
    fun familySwitchesAndRenames() {
        val pack =
            merge(
                switches =
                    listOf(
                        FamilySwitchRow("political", false),
                        FamilySwitchRow("vas", true, "PROMO"),
                        FamilySwitchRow("vanished-family", false),
                        FamilySwitchRow("oldname", false),
                    ),
                renamed = mapOf("oldname" to "scam"),
            )
        assertThat(pack.family("political")!!.enabled).isFalse()
        assertThat(pack.family("vas")!!.outcomeOverride).isEqualTo(PackOutcome.PROMO)
        assertThat(pack.family("scam")!!.enabled).isFalse()
        assertThat(pack.family("marketing")!!.enabled).isTrue()
        assertThat(pack.overlayReport.droppedSwitches).containsExactly("vanished-family")
        assertThat(pack.overlayReport.renamedFamilies).containsExactly("oldname", "scam")
    }

    @Test
    fun editsSurviveAPackUpdateThatKeepsTheTexts() {
        // The phrase id depends on the text only, so a revision bump with unchanged text keeps the edit.
        val rows = listOf(OverlayRow("marketing", first.id, first.text, OverlayRow.ACTION_DISABLE), add("kept add"))
        val v1 = IranPackMerge.merge(base, IranOverlay(rows))
        val bumped = IranPackMerge.base(IranPackTestSupport.asset.copy(version = "9.9.9", fingerprint = "f".repeat(64))) { it }
        val v2 = IranPackMerge.merge(bumped, IranOverlay(rows))
        assertThat(v2.family("marketing")!!.phrases.map { it.id }).isEqualTo(v1.family("marketing")!!.phrases.map { it.id })
        assertThat(v2.overlayReport.isEmpty).isTrue()
    }

    @Test
    fun canonicalPhrase() {
        assertThat(OverlayPhrases.canonical("  Sale ")).isEqualTo("sale")
        assertThat(OverlayPhrases.canonical("")).isNull()
        assertThat(OverlayPhrases.canonical("a\nb")).isNull()
        assertThat(OverlayPhrases.canonical("x".repeat(500))).isNull()
        assertThat(OverlayPhrases.hash8("abc")).isEqualTo("ba7816bf")
    }
}
