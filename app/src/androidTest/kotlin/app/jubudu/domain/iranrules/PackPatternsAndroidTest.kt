package app.jubudu.domain.iranrules

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/**
 * Compiles every pattern of the Iranian pack with the ANDROID regex engine (ICU), which differs
 * from the JVM (docs/regex-facts.md), and runs each once. No pattern may throw. Also checks that
 * the Kotlin compiler still reproduces the asset's regex on the device.
 */
class PackPatternsAndroidTest {
    @get:Rule
    val timeout: Timeout = Timeout(120, TimeUnit.SECONDS)

    private val asset: IranPackAsset by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.assets.open(IranPackAsset.ASSET_PATH).use { IranPackAsset.parse(it.readBytes().toString(Charsets.UTF_8)) }
    }

    private fun allRegexes(): List<String> =
        asset.families.flatMap { f -> f.phrases.map { it.regex } } +
            asset.brands.flatMap { b -> b.names.map { it.regex } } +
            asset.relationship.notEvidence.map { it.regex } +
            asset.finance.banks.flatMap { b -> b.templates.map { it.regex } } +
            asset.finance.merchants.map { it.regex }

    @Test
    fun everyPatternCompilesAndRunsOnAndroid() {
        val regexes = allRegexes()
        assertTrue("pack has patterns", regexes.size > 500)
        val failures = ArrayList<String>()
        for (regex in regexes) {
            try {
                PhraseCompiler.toPattern(regex).matcher("کد 12345 abc").find()
            } catch (e: Exception) {
                failures.add("${e.javaClass.simpleName}: $regex")
            }
        }
        assertEquals("patterns that failed on this device", emptyList<String>(), failures)
    }

    @Test
    fun theKotlinCompilerReproducesTheAssetRegexOnTheDevice() {
        for (f in asset.families) {
            for (p in f.phrases) {
                if (p.text.startsWith("re:")) continue
                assertEquals(p.text, p.regex, PhraseCompiler.compile(p.text).regex)
            }
        }
        for (b in asset.brands) {
            for (n in b.names) assertEquals(n.text, n.regex, PhraseCompiler.compile(n.text).regex)
        }
        for (n in asset.relationship.notEvidence) {
            assertEquals(n.text, n.regex, PhraseCompiler.compile(n.text).regex)
        }
    }

    @Test
    fun aCompiledPhraseMatchesItselfOnAndroid() {
        val phrase = asset.families.flatMap { it.phrases }.first { it.text == "حراج" }
        val p = PhraseCompiler.toPattern(phrase.regex)
        assertTrue(p.matcher("x حراج y").find())
        assertTrue(!p.matcher("کحراج").find())
    }
}
