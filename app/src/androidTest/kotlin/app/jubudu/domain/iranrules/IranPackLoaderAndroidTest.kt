package app.jubudu.domain.iranrules

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.jubudu.data.iranrules.IranPackLoader
import app.jubudu.data.repository.SenderNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pack snapshot on the ANDROID regex engine: parses the real asset, converts it, compiles every pattern
 * (including the `with`, `words` and `weak=` lists), and logs the load time. The bound is generous on purpose
 * (an emulator without hardware acceleration is slow); the number in the log is the measurement.
 */
class IranPackLoaderAndroidTest {
    private fun assetText(): String {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.assets.open(IranPackAsset.ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun loadsAndCompilesEveryPatternOnAndroidWithinABound() {
        val text = assetText()
        val t0 = System.nanoTime()
        val asset = IranPackAsset.parse(text)
        val base = IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }
        val pack = IranPackMerge.merge(base, IranOverlay.EMPTY)
        val parseMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        val compiled = pack.compileAll()
        val compileMs = (System.nanoTime() - t1) / 1_000_000
        Log.i("JubuduFacts", "IRAN_PACK_LOAD parseMs=$parseMs compileAllMs=$compileMs patterns=$compiled")
        println("IRAN_PACK_LOAD parseMs=$parseMs compileAllMs=$compileMs patterns=$compiled")
        assertTrue("patterns compiled: $compiled", compiled > 650)
        assertTrue("parse+convert took $parseMs ms", parseMs < 5_000)
        assertTrue("compile-all took $compileMs ms", compileMs < 30_000)
        for (t in pack.allTexts()) assertEquals(t.regex, t.pattern.pattern())
    }

    @Test
    fun brandSenderIdsKeyLikeARealSenderOnAndroid() {
        val asset = IranPackAsset.parse(assetText())
        val pack = IranPackMerge.merge(IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }, IranOverlay.EMPTY)
        val ids = pack.brands.flatMap { it.senderIds }
        assertEquals(54, ids.size)
        assertEquals(16, ids.count { id -> !id.all { it in 'A'..'Z' || it in '0'..'9' } })
        assertTrue(pack.brandForSenderId(SenderNormalizer.normalize(".Irancell.", null)) != null)
    }

    /** Every shape the user-phrase validation accepts must evaluate quickly on the ICU engine against 1,000 and 5,000 characters. */
    @Test
    fun acceptedUserPhraseShapesEvaluateFastOnPathologicalInputOnAndroid() {
        val shapes = listOf("ab{n}", "ab{gap}cd{gap}ef", "{n}ab{n}", "ab{n}cd{n}ef{n}", "ab{gap}cd{n}ef", "ab {gap} cd {gap} ef", "*ab*")
        val inputs =
            listOf(1000, 5000).flatMap { n ->
                listOf("a".repeat(n), "1".repeat(n), "ab".repeat(n / 2), "ab1".repeat(n / 3), " ".repeat(n), "ab cd ".repeat(n / 6))
            }
        for (shape in shapes) {
            val text = OverlayPhrases.canonical(shape)
            assertTrue("shape accepted: $shape", text != null)
            val pattern = CompiledText.of(text!!).pattern
            val t0 = System.nanoTime()
            for (input in inputs) pattern.matcher(input).find()
            val ms = (System.nanoTime() - t0) / 1_000_000
            Log.i("JubuduFacts", "IRAN_USER_SHAPE shape=$shape ms=$ms")
            assertTrue("shape $shape took $ms ms", ms < 10_000)
        }
        // The shapes the validation refuses stay refused on the device too.
        for (bad in listOf("x{n}{n}", "x{gap}{gap}y", "a{gap}b{gap}c{gap}d", "a")) assertTrue(bad, OverlayPhrases.canonical(bad) == null)
    }
}
