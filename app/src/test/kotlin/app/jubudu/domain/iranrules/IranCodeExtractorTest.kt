package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class IranCodeExtractorTest {
    private val extractor = IranCodeExtractor(IranPackTestSupport.asset)
    private val fixtures = CodeFixtures.parse(IranPackTestSupport.repoFile("testdata/persian/codes/fixtures.jsonl").readText())

    @Test
    fun `fixture file is large enough and ids are unique`() {
        assertThat(fixtures.size).isAtLeast(120)
        assertThat(fixtures.map { it.id }).containsNoDuplicates()
    }

    @Test
    fun `every fixture gives the expected outcome`() {
        val failures = fixtures.mapNotNull { CodeFixtures.check(extractor, it) }
        assertWithMessage(failures.joinToString("\n")).that(failures).isEmpty()
    }

    @Test
    fun `every rule of rules md has a positive and a negative fixture`() {
        for (n in 1..14) {
            val rule = "R$n"
            val of = fixtures.filter { rule in it.rules }
            assertWithMessage("positive fixture for $rule").that(of.any { it.expectCode != null }).isTrue()
            assertWithMessage("negative fixture for $rule").that(of.any { it.expectNone != null }).isTrue()
        }
    }

    @Test
    fun `offsets point into the original text with direction marks and half-spaces`() {
        val body = "‏کد‌تایید: ‫۴۸۲۹۱۳‬"
        val r = extractor.extract(body) as CodeResult.Code
        assertThat(r.value).isEqualTo("482913")
        assertThat(body.substring(r.start, r.endExclusive)).isEqualTo("۴۸۲۹۱۳")
    }

    @Test
    fun `offsets survive cleanup of an earlier link`() {
        val body = "see https://example.com/x then کد تایید: 556677"
        val r = extractor.extract(body) as CodeResult.Code
        assertThat(body.substring(r.start, r.endExclusive)).isEqualTo("556677")
    }

    @Test
    fun `joined English form spans both groups`() {
        val body = "Use 482 913 to verify your login"
        val r = extractor.extract(body) as CodeResult.Code
        assertThat(body.substring(r.start, r.endExclusive)).isEqualTo("482 913")
    }

    @Test
    fun `results do not depend on the sender`() {
        val a = extractor.extract("کد تایید: 123456", "Bank Shahr")
        val b = extractor.extract("کد تایید: 123456", null)
        assertThat(a).isEqualTo(b)
    }

    @Test
    fun `text without any keyword never gives a code`() {
        val alphabet = "ab12 34-5/.,:*#@ سلام خرید ۱۲۳ \n"
        val rnd = java.util.Random(7)
        repeat(300) {
            val s = buildString { repeat(rnd.nextInt(120)) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
            val r = extractor.extract(s)
            assertWithMessage("input '$s'").that(r is CodeResult.Code && r.step != CodeStep.BARE_BANK_FORM).isFalse()
        }
    }

    @Test
    fun `performance over the fixtures and pathological input`() {
        repeat(5) { fixtures.forEach { extractor.extract(it.body, it.sender) } }
        var total = 0L
        var worst = 0L
        var runs = 0
        repeat(20) {
            for (f in fixtures) {
                val t0 = System.nanoTime()
                extractor.extract(f.body, f.sender)
                val d = System.nanoTime() - t0
                total += d
                if (d > worst) worst = d
                runs++
            }
        }
        val meanMs = total / runs / 1e6
        val worstMs = worst / 1e6
        println("code extractor over ${fixtures.size} fixtures: mean $meanMs ms, worst $worstMs ms")
        assertThat(meanMs).isLessThan(20.0)
        assertThat(worstMs).isLessThan(250.0)

        val pathological =
            listOf(
                "1".repeat(5000),
                "کد تایید: " + "1".repeat(5000),
                "کد ".repeat(5000),
                "کد تایید ".repeat(5000),
                "code ".repeat(5000),
                "کد تایید: 12 ".repeat(5000),
                "@".repeat(5000),
                " ".repeat(5000) + "کد 1234",
                "a1 ".repeat(5000) + "کد تایید",
                "-".repeat(5000),
                "کد 12345678901234567890-".repeat(500),
                "123 456 to verify ".repeat(300),
            )
        // Spec 6.2: 50 ms per adversarial message (the extractor caps bodies at 1,000 characters). Warmed-up median of 9 runs.
        pathological.forEach { extractor.extract(it) }
        for (p in pathological) {
            val times =
                List(9) {
                    val t0 = System.nanoTime()
                    extractor.extract(p)
                    (System.nanoTime() - t0) / 1e6
                }.sorted()
            val median = times[times.size / 2]
            println("pathological ${p.take(12).replace('\n', ' ')}... length ${p.length}: median $median ms, worst ${times.last()} ms")
            assertWithMessage("median for ${p.take(12)}").that(median).isLessThan(50.0)
        }
    }
}
