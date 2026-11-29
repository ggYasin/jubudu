package app.jubudu.domain.iranrules

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the invented code fixtures (`testdata/persian/codes/fixtures.jsonl`, packaged as test assets) through the
 * extractor on the device. The Android regex engine (ICU) differs from the JVM (docs/regex-facts.md); the outcomes
 * must be identical, so this runs the very same check as the JVM test.
 */
class IranCodeExtractorAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private val extractor: IranCodeExtractor by lazy {
        instrumentation.targetContext.assets.open(IranPackAsset.ASSET_PATH).use {
            IranCodeExtractor(IranPackAsset.parse(it.readBytes().toString(Charsets.UTF_8)))
        }
    }

    private val fixtures: List<CodeFixtures.Fixture> by lazy {
        val assets = instrumentation.context.assets
        val text = assets.open("fixtures.jsonl").use { it.readBytes().toString(Charsets.UTF_8) }
        CodeFixtures.parse(text)
    }

    @Test
    fun everyFixtureGivesTheSameOutcomeAsOnTheJvm() {
        assertTrue("fixtures loaded", fixtures.size >= 120)
        val failures = fixtures.mapNotNull { CodeFixtures.check(extractor, it) }
        assertEquals(failures.joinToString("\n"), emptyList<String>(), failures)
    }

    @Test
    fun pathologicalInputsFinishQuickly() {
        val inputs =
            listOf(
                "1".repeat(5000),
                "کد تایید ".repeat(5000),
                "code ".repeat(5000),
                "کد تایید: " + "1".repeat(5000),
                "@".repeat(5000),
            )
        inputs.forEach { extractor.extract(it) }
        for (p in inputs) {
            val times =
                List(5) {
                    val t0 = System.nanoTime()
                    extractor.extract(p)
                    (System.nanoTime() - t0) / 1_000_000
                }.sorted()
            val median = times[times.size / 2]
            android.util.Log.i(
                "IranCodeExtractor",
                "pathological ${p.take(8)} length ${p.length}: median $median ms, worst ${times.last()} ms",
            )
            assertTrue("pathological input took a median of $median ms", median < 200)
        }
    }
}
