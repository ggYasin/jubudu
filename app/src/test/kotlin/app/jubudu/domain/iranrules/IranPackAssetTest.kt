package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class IranPackAssetTest {
    @get:Rule
    val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    private val asset = IranPackTestSupport.asset

    private fun packLines(rel: String): List<String> = IranPackTestSupport.repoFile("rules/iran/pack/$rel").readLines()

    /** Phrase lines of a source file: not blank, not a comment or header, notes removed. */
    private fun phraseLines(rel: String): List<String> =
        packLines(rel)
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.substringBefore(" # ").trim(' ') }

    @Test
    fun identityMatchesThePackFile() {
        val props =
            packLines("PACK")
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        assertThat(asset.id).isEqualTo(props["id"])
        assertThat(asset.version).isEqualTo(props["version"])
        assertThat(asset.format.toString()).isEqualTo(props["format"])
        assertThat(asset.fingerprint).matches("[0-9a-f]{64}")
    }

    @Test
    fun everyPhraseFileIsAFamilyWithItsHeaderKindAndPhraseCount() {
        val phraseKinds =
            setOf(
                "block",
                "protect",
                "keywords",
                "keywords-after",
                "context",
                "skip",
                "cleanup",
                "qualifier",
                "reject-after",
                "reject-before",
                "veto",
            )
        val packDir = IranPackTestSupport.repoFile("rules/iran/pack")
        val txtFiles =
            packDir
                .walkTopDown()
                .filter { it.isFile && it.extension == "txt" }
                .map { it.relativeTo(packDir).invariantSeparatorsPath }
                .sorted()
                .toList()
        val byFile = asset.families.associateBy { it.file }
        var phraseFiles = 0
        for (rel in txtFiles) {
            val header = packLines(rel).first()
            assertWithMessage("header of %s", rel).that(header).startsWith("#! kind=")
            val kind = header.removePrefix("#! kind=").takeWhile { it != ' ' }
            if (kind in phraseKinds) {
                phraseFiles++
                val family = byFile[rel]
                assertWithMessage("family for %s", rel).that(family).isNotNull()
                assertThat(family!!.kind).isEqualTo(kind)
                assertWithMessage("phrase count of %s", rel).that(family.phrases).hasSize(phraseLines(rel).size)
                assertThat(family.phrases.map { it.text }).containsExactlyElementsIn(phraseLines(rel)).inOrder()
            }
        }
        assertThat(asset.families).hasSize(phraseFiles)
    }

    @Test
    fun brandsLinkHostsAndRelationshipCountsMatchTheirFiles() {
        assertThat(asset.brands).hasSize(phraseLines("spam/brands.txt").size)
        assertThat(asset.brands.map { it.key })
            .containsExactlyElementsIn(phraseLines("spam/brands.txt").map { it.substringBefore('|').trim() })
            .inOrder()
        assertThat(asset.linkHostsGeneric).containsExactlyElementsIn(phraseLines("spam/link-hosts-generic.txt")).inOrder()
        assertThat(asset.relationship.notEvidence.map { it.text })
            .containsExactlyElementsIn(phraseLines("spam/relationship.txt"))
            .inOrder()
        val settingsHeader = packLines("spam/settings.txt").first()
        for ((k, v) in asset.settings) assertThat(settingsHeader).contains("$k=$v")
        assertThat(asset.settings).hasSize(4)
    }

    @Test
    fun phraseIdsAreFamilyNamePlusEightHexAndUniquePerFamily() {
        for (f in asset.families) {
            val ids = f.phrases.map { it.id }
            assertThat(ids).containsNoDuplicates()
            for (p in f.phrases) assertThat(p.id).matches(Regex.escape(f.name) + ":[0-9a-f]{8}")
        }
    }

    @Test
    fun noNoteOrPurposeReachesTheAsset() {
        val text = IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText()
        assertThat(text).doesNotContain("purpose")
    }
}
