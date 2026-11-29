package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The bundled pack converted to the in-memory snapshot, against the real asset. */
class IranPackLoadTest {
    private val asset = IranPackTestSupport.asset
    private val base = IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }
    private val pack = IranPackMerge.merge(base, IranOverlay.EMPTY)

    private fun phraseLines(rel: String): List<String> =
        IranPackTestSupport
            .repoFile("rules/iran/pack/$rel")
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }

    @Test
    fun phraseCountsPerFileEqualTheSourceFiles() {
        for (f in pack.families) {
            if (f.kind == "brands") continue
            assertThat(f.phrases.size).isEqualTo(phraseLines(f.file).size)
            assertThat(f.phrases.none { it.userAdded }).isTrue()
        }
        assertThat(pack.notEvidence.size).isEqualTo(phraseLines("spam/relationship.txt").size)
        assertThat(pack.brands.size).isEqualTo(phraseLines("spam/brands.txt").size)
        assertThat(pack.linkHostsGeneric.size).isEqualTo(phraseLines("spam/link-hosts-generic.txt").size)
    }

    @Test
    fun exposesFamiliesWithStrengthDefaultOutcomeAndProtectClasses() {
        val marketing = pack.family("marketing")!!
        assertThat(marketing.defaultOutcome).isEqualTo("marketing")
        assertThat(marketing.strength).isEqualTo(PackStrength.MEDIUM)
        assertThat(marketing.enabled).isTrue()
        assertThat(pack.family("political")!!.strength).isEqualTo(PackStrength.STRONG)
        assertThat(pack.protectClasses.map { it.name }).containsAtLeast("bank", "order", "service", "code", "contact")
        assertThat(pack.blockFamilies.map { it.name }).contains("scam")
        assertThat(pack.settings).containsKey("state_broadcast")
        assertThat(pack.relationshipFrom).containsExactly("code", "bank", "order", "service")
        assertThat(pack.notEvidence).isNotEmpty()
        assertThat(pack.linkHostsGeneric).isNotEmpty()
        assertThat(pack.families.map { it.name }).containsNoDuplicates()
    }

    @Test
    fun rawListsAreCompiledHere() {
        val order = pack.family("order")!!.phrases.first { it.section.with.isNotEmpty() }
        assertThat(order.section.with.size).isGreaterThan(1)
        val broadcast = pack.family("state-broadcast")!!.phrases.first { it.section.words.isNotEmpty() }
        assertThat(broadcast.section.words.size).isGreaterThan(5)
        val keywords = pack.family("keywords")!!
        assertThat(keywords.weak.map { it.text }).contains("کد")
        // A codes keyword's `with` is ONE phrase, never split on commas.
        assertThat(
            keywords.phrases
                .first { it.section.with.isNotEmpty() }
                .section.with
                .map { it.text },
        ).containsExactly("بلیت امنیتی")
    }

    @Test
    fun compileAllOnJvm() {
        val n = pack.compileAll()
        assertThat(n).isGreaterThan(650)
        // The compiled lists match what the compiler makes of their text.
        for (t in pack.allTexts()) assertThat(t.pattern.pattern()).isEqualTo(t.regex)
    }

    @Test
    fun brandSenderIdsAreKeyedAsTheNormalizerKeysARealSender() {
        val ids = pack.brands.flatMap { it.senderIds }
        assertThat(ids).hasSize(54)
        for (id in ids) assertThat(SenderNormalizer.normalize(id, null)).isEqualTo(id)
        val notPlain = ids.filterNot { Regex("[A-Z0-9]+").matches(it) }
        assertThat(notPlain)
            .containsExactly(
                "B.PASARGAD",
                "BANK SHAHR",
                "BANK MELLI",
                "BANK MELLAT",
                "BANK MASKAN",
                "MASKAN BANK",
                "V.MASKAN",
                "B.KARAFARIN",
                "E-CHARGE",
                "ECHARGE APP",
                ".IRANCELL.",
                "MY_IRANCELL",
                "HAMRAH AVAL",
                "HAMRAH_AVAL",
                "HAMRAHE MAN",
                "ALIBABA.IR",
            )
        assertThat(notPlain).hasSize(16)
        // A real sender written in another case finds its brand.
        assertThat(pack.brandForSenderId(SenderNormalizer.normalize("Bank Shahr", null))?.key).isEqualTo("shahr")
        assertThat(pack.brandForSenderId(SenderNormalizer.normalize(".Irancell.", null))?.key).isEqualTo("irancell")
        assertThat(pack.brandForSenderId("NOBODY")).isNull()
    }

    @Test
    fun brandLookupByLinkDomainUsesSuffixMatchOnTheRegisteredDomain() {
        val brand = pack.brands.first { it.domains.isNotEmpty() }
        val d = brand.domains.first()
        assertThat(pack.brandForDomain(d)?.key).isEqualTo(brand.key)
        assertThat(pack.brandForDomain("WWW.$d")?.key).isEqualTo(brand.key)
        assertThat(pack.brandForDomain("https://pay.sub.$d/x?y=1")?.key).isEqualTo(brand.key)
        assertThat(pack.brandForDomain("not$d")).isNull()
        assertThat(pack.brandForDomain("example.invalid")).isNull()
        assertThat(pack.brandForDomain("ir")).isNull()
    }
}
