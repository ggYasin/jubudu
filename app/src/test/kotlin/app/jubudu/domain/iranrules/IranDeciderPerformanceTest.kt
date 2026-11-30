package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Per-message time of the analyser and decider on pathological input (rules-port-spec 3.6: the hard stop is 50 ms; here, warmed median). */
class IranDeciderPerformanceTest {
    private val asset = IranPackAsset.parse(IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText())
    private val pack = IranPackMerge.merge(IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }, IranOverlay.EMPTY)
    private val analyser = IranAnalyser(pack)

    private fun time(body: String): Double {
        fun once(): Double {
            val t0 = System.nanoTime()
            val a = analyser.analyse(body, "30001234", "30001234", isContact = false)
            IranDecider.decide(a, pack)
            return (System.nanoTime() - t0) / 1_000_000.0
        }
        repeat(3) { once() }
        val xs = List(9) { once() }.sorted()
        return xs[xs.size / 2]
    }

    private fun repeatedPhrases(): String {
        val phrases =
            (pack.blockFamilies + pack.protectClasses).flatMap { f -> f.phrases.map { IranPackTestSupport.instantiate(it.text) } }
        val sb = StringBuilder()
        var i = 0
        while (sb.length < 5000) sb.append(phrases[i++ % phrases.size]).append(' ')
        return sb.toString().take(5000)
    }

    @Test
    fun pathologicalInputsStayWithin50MsOnTheJvm() {
        pack.compileAll()
        val cases =
            linkedMapOf(
                "5000 chars of family phrases" to repeatedPhrases(),
                "200 short links" to "a.ir ".repeat(200),
                "200 long links in 5000 chars" to "https://www.example.com/a?b=1 ".repeat(200).take(5000),
                "5000 digits" to "1".repeat(5000),
                "5000 percent signs" to "%".repeat(5000),
                "5000 dots and letters" to "a.".repeat(2500),
                "5000 spaces" to " ".repeat(5000),
                "5000 hyphens and letters" to "a-".repeat(2500),
                "scheme repeated" to "http://".repeat(700),
                "gap phrase fodder" to ("امتیاز " + "x".repeat(24) + " به حساب ").repeat(100),
                "digits and currency" to "قبض ".repeat(250) + "12 ".repeat(1000),
                "persian letters" to "ا".repeat(5000),
            )
        val results = ArrayList<String>()
        for ((name, body) in cases) {
            val ms = time(body)
            results.add("$name=${"%.2f".format(ms)}ms")
            assertThat(ms).isLessThan(50.0)
        }
        println("IRAN_DECIDER_PATHOLOGICAL_MEDIAN_MS ${results.joinToString(" ")}")
    }
}
