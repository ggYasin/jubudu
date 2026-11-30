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
        id: String = OverlayPhrases.addedId(OverlayPhrases.canonical(text)!!),
        family: String = "marketing",
    ) = OverlayRow(family, id, text, OverlayRow.ACTION_ADD, 1L)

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
    fun aPhraseTakesNoOutcomeOnlyDisableAndAddExist() {
        val pack =
            merge(
                listOf(
                    OverlayRow("marketing", second.id, second.text, OverlayRow.ACTION_OUTCOME, outcome = "SPAM"),
                    OverlayRow("marketing", "add:00000000", "another one", OverlayRow.ACTION_ADD, 1L, outcome = "PROMO"),
                ),
            )
        assertThat(pack.overlayReport.dropped.map { it.reason }).containsExactly(DroppedOverlay.Reason.NOT_ALLOWED)
        assertThat(
            pack.overlayReport.dropped
                .single()
                .phraseId,
        ).isEqualTo(second.id)
        // The added phrase is kept (its outcome column is ignored) and takes its family's outcome.
        assertThat(
            pack
                .family("marketing")!!
                .phrases
                .last()
                .userAdded,
        ).isTrue()
    }

    @Test
    fun vanishedTargetIsDroppedAndReported() {
        val rows =
            listOf(
                OverlayRow("marketing", "marketing:deadbeef", "gone phrase", OverlayRow.ACTION_DISABLE),
                OverlayRow("marketing", "marketing:cafebabe", "gone too", OverlayRow.ACTION_DISABLE),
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
        assertThat(pack.overlayReport.dropped.map { it.reason })
            .containsExactly(DroppedOverlay.Reason.ALREADY_ADDED, DroppedOverlay.Reason.ALREADY_SHIPPED)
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

    @Test
    fun protectClassesTakeOnlyAddedPhrases() {
        val bank = base.families.first { it.name == "bank" }
        val p = bank.phrases[0]
        val rows =
            listOf(
                OverlayRow("bank", p.id, p.text, OverlayRow.ACTION_DISABLE),
                OverlayRow("bank", p.id, p.text, OverlayRow.ACTION_OUTCOME, outcome = "SPAM"),
                add("my bank words", family = "bank"),
            )
        val pack = merge(rows, listOf(FamilySwitchRow("bank", false, "SPAM"), FamilySwitchRow("code", false)))
        val f = pack.family("bank")!!
        assertThat(f.enabled).isTrue()
        assertThat(f.outcomeOverride).isNull()
        assertThat(f.phrases.map { it.id }).contains(p.id)
        assertThat(f.phrases.count { it.userAdded }).isEqualTo(1)
        assertThat(pack.family("code")!!.enabled).isTrue()
        val reasons = pack.overlayReport.dropped.map { it.reason }
        assertThat(reasons).containsExactly(DroppedOverlay.Reason.NOT_ALLOWED, DroppedOverlay.Reason.NOT_ALLOWED)
        assertThat(pack.overlayReport.ignoredSwitches).containsExactly("bank", "code")
        // Not deletable: the report stays on every load.
        assertThat(pack.overlayReport.deletable).isEmpty()
        assertThat(pack.overlayReport.problems).hasSize(2)
        // A class with no phrase list takes no added phrase.
        val onCode = merge(listOf(add("some code word", family = "code")))
        assertThat(
            onCode.overlayReport.dropped
                .single()
                .reason,
        ).isEqualTo(DroppedOverlay.Reason.NOT_ALLOWED)
    }

    @Test
    fun outcomesOnlyOnBlockFamiliesAndOnlyAllowedOnes() {
        val vas = base.families.first { it.name == "vas" }
        val v = vas.phrases[0]
        val pack =
            merge(
                listOf(
                    OverlayRow("vas", v.id, v.text, OverlayRow.ACTION_OUTCOME, outcome = "OK"),
                    OverlayRow("keywords", "keywords:00000000", "x", OverlayRow.ACTION_OUTCOME, outcome = "SPAM"),
                ),
                listOf(FamilySwitchRow("vas", true, "OK"), FamilySwitchRow("marketing", true, "OK")),
            )
        assertThat(
            pack.overlayReport.dropped.map {
                it.reason
            },
        ).containsExactly(DroppedOverlay.Reason.NOT_ALLOWED, DroppedOverlay.Reason.NOT_ALLOWED)
        assertThat(pack.family("vas")!!.outcomeOverride).isNull()
        assertThat(pack.family("marketing")!!.outcomeOverride).isEqualTo(PackOutcome.OK)
    }

    @Test
    fun userPhrasesOfAGoneFamilyOrInvalidTextAreKeptAsProblemsNotDeleted() {
        val pack = merge(listOf(add("my phrase", family = "gone-family"), OverlayRow("marketing", "add:0", "x", OverlayRow.ACTION_ADD)))
        assertThat(pack.overlayReport.problems.map { it.reason })
            .containsExactly(DroppedOverlay.Reason.FAMILY_GONE, DroppedOverlay.Reason.INVALID)
        assertThat(pack.overlayReport.deletable).isEmpty()
    }

    @Test
    fun renamedFamilyKeepsTheUsersPhrasesThroughTheAsset() {
        val asset = IranPackTestSupport.asset
        val renamedAsset =
            asset.copy(
                families = asset.families.map { if (it.name == "marketing") it.copy(name = "advertising") else it },
                renamed = mapOf("marketing" to "advertising"),
            )
        val b = IranPackMerge.base(renamedAsset) { it }
        val pack = IranPackMerge.merge(b, IranOverlay(listOf(add("renamed keeps me"))))
        assertThat(
            pack
                .family("advertising")!!
                .phrases
                .last()
                .text,
        ).isEqualTo("renamed keeps me")
        assertThat(pack.overlayReport.renamedFamilies).containsExactly("marketing", "advertising")
        assertThat(pack.overlayReport.problems).isEmpty()
    }

    @Test
    fun distinctTextsCompileOnce() {
        val cache = base.cache
        val total = base.families.sumOf { f -> f.phrases.sumOf { 1 + it.section.with.size + it.section.words.size } }
        assertThat(cache.size).isLessThan(total)
    }

    private fun rejected(s: String) = OverlayPhrases.validate(s).error

    @Test
    fun userPhraseValidationRules() {
        assertThat(rejected("a{gap}b{gap}c{gap}d")).isEqualTo(PhraseError.TOO_MANY_GAPS)
        assertThat(rejected("x{n}{n}")).isEqualTo(PhraseError.ADJACENT_QUANTIFIERS)
        assertThat(rejected("x{gap}{gap}y")).isEqualTo(PhraseError.ADJACENT_QUANTIFIERS)
        assertThat(rejected("x{n}~{n}y")).isEqualTo(PhraseError.ADJACENT_QUANTIFIERS)
        assertThat(rejected("x{n}{gap}{n}")).isEqualTo(PhraseError.ADJACENT_QUANTIFIERS)
        assertThat(rejected("ab{gap} {gap}cd")).isEqualTo(PhraseError.ADJACENT_QUANTIFIERS)
        assertThat(rejected("a")).isEqualTo(PhraseError.TOO_SHORT_LITERAL)
        assertThat(rejected("{n}")).isEqualTo(PhraseError.TOO_SHORT_LITERAL)
        for (c in listOf("(", ")", "[", "]", "|", "\\")) assertThat(rejected("ab${c}cd")).isEqualTo(PhraseError.FORBIDDEN_CHAR)
        assertThat(rejected("x".repeat(121))).isEqualTo(PhraseError.TOO_LONG)
        assertThat(rejected("")).isEqualTo(PhraseError.EMPTY)
        assertThat(rejected("ab\ncd")).isEqualTo(PhraseError.LINE_BREAK)
        for (ok in listOf("ab{n}", "ab{gap}cd{gap}ef", "ab{n} cd{n}", "{n} ab", "*sale*", "ab{gap}1{n}")) assertThat(rejected(ok)).isNull()
    }

    @Test
    fun everyAcceptedShapeEvaluatesFastOnPathologicalInput() {
        val shapes =
            listOf("ab{n}", "ab{gap}cd{gap}ef", "{n}ab{n}", "ab{n}cd{n}ef{n}", "ab{gap}cd{n}ef", "ab {gap} cd {gap} ef", "*ab*")
        val inputs =
            listOf(1000, 5000).flatMap { n ->
                listOf("a".repeat(n), "1".repeat(n), "ab".repeat(n / 2), "ab1".repeat(n / 3), " ".repeat(n), "ab cd ".repeat(n / 6))
            }
        for (shape in shapes) {
            val pattern = CompiledText.of(OverlayPhrases.canonical(shape)!!).pattern
            val t0 = System.nanoTime()
            for (text in inputs) pattern.matcher(text).find()
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertThat(ms).isLessThan(5_000L)
        }
    }
}
