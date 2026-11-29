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
        Log.i("IranPackLoad", "IRAN_PACK_LOAD parseMs=$parseMs compileAllMs=$compileMs patterns=$compiled")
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
}
