package app.jubudu.domain.iranrules

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The invented spam fixtures (`testdata/persian/spam/decisions.jsonl`, shipped as test assets) on the ANDROID regex engine: the
 * same file, the same runner as the JVM test (`IranDecisionFixtureTest`), so a difference between ICU and the JVM shows up here.
 */
class IranDecisionFixturesAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** The fixture file: a test asset, or a classpath resource of the test APK (both are packaged from `testdata/persian/spam`). */
    private fun fixtureText(): String {
        val name = IranDecisionFixtures.FILE
        val fromAssets =
            runCatching {
                instrumentation.context.assets
                    .open(name)
                    .use { it.readBytes() }
            }.getOrNull()
        val bytes =
            fromAssets
                ?: javaClass.classLoader?.getResourceAsStream(name)?.use { it.readBytes() }
                ?: error("$name not found; test assets: ${instrumentation.context.assets.list("")?.toList()}")
        return bytes.toString(Charsets.UTF_8)
    }

    private fun pack(): IranPack {
        val text =
            instrumentation.targetContext.assets
                .open(IranPackAsset.ASSET_PATH)
                .use { it.readBytes().toString(Charsets.UTF_8) }
        return IranDecisionFixtures.pack(text)
    }

    @Test
    fun everyFixtureGivesTheSameVerdictOnTheDevice() {
        val fixtures = IranDecisionFixtures.parse(fixtureText())
        assertTrue("fixtures: ${fixtures.size}", fixtures.size >= 150)
        assertEquals(emptyList<String>(), IranDecisionFixtures.mismatches(pack(), fixtures))
    }

    @Test
    fun timesAreLoggedAndPathologicalInputStaysFast() {
        val pack = pack()
        pack.compileAll()
        val analyser = IranAnalyser(pack)
        val fixtures = IranDecisionFixtures.parse(fixtureText())
        for (f in fixtures) IranDecisionFixtures.run(analyser, pack, f)
        val times = LongArray(fixtures.size)
        for ((i, f) in fixtures.withIndex()) {
            val t0 = System.nanoTime()
            IranDecisionFixtures.run(analyser, pack, f)
            times[i] = System.nanoTime() - t0
        }
        val mean = times.average() / 1_000_000.0
        val worst = times.max() / 1_000_000.0
        val phrases =
            (pack.blockFamilies + pack.protectClasses).flatMap { f ->
                f.phrases.map {
                    it.text
                        .replace("{n}", "123")
                        .replace("{gap}", "xxxxxxxxxx")
                        .replace("~", "")
                        .trim('*')
                }
            }
        val adversarial = StringBuilder()
        var i = 0
        while (adversarial.length < 5000) adversarial.append(phrases[i++ % phrases.size]).append(' ')
        val bodies = listOf(adversarial.toString(), "a.ir ".repeat(200), "https://www.example.com/a?b=1 ".repeat(200), "1".repeat(5000))
        var pathWorst = 0.0
        for (b in bodies) {
            val t0 = System.nanoTime()
            IranDecisionFixtures.run(analyser, pack, fixtures.first(), body = b)
            pathWorst = maxOf(pathWorst, (System.nanoTime() - t0) / 1_000_000.0)
        }
        Log.i("JubuduFacts", "IRAN_DECIDER_TIME n=${fixtures.size} meanMs=$mean worstMs=$worst pathologicalWorstMs=$pathWorst")
        println("IRAN_DECIDER_TIME n=${fixtures.size} meanMs=$mean worstMs=$worst pathologicalWorstMs=$pathWorst")
        // Generous bound: a software-emulated emulator is slow; the logged numbers are the measurement (spec 6.2 target: 50 ms).
        assertTrue("worst fixture $worst ms", worst < 500.0)
        assertTrue("pathological $pathWorst ms", pathWorst < 500.0)
    }
}
