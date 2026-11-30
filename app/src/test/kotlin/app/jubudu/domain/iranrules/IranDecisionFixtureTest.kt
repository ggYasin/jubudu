package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The invented fixtures of `testdata/persian/spam` on the JVM (the same file runs on a device: `IranDecisionFixturesAndroidTest`). */
class IranDecisionFixtureTest {
    private val pack = IranDecisionFixtures.pack(IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText())
    private val fixtures =
        IranDecisionFixtures.parse(IranPackTestSupport.repoFile("testdata/persian/spam/${IranDecisionFixtures.FILE}").readText())

    @Test
    fun everyFixtureGivesItsExpectedVerdict() {
        assertThat(IranDecisionFixtures.mismatches(pack, fixtures)).isEmpty()
    }

    @Test
    fun atLeast150UniqueFixtures() {
        assertThat(fixtures.size).isAtLeast(150)
        assertThat(fixtures.map { it.id }).containsNoDuplicates()
    }

    @Test
    fun everyFamilyAndProtectClassHasAPositiveAndANegativeCase() {
        val names = pack.blockFamilies.map { it.name } + pack.protectClasses.map { it.name }
        for (n in names) {
            val positives = fixtures.filter { f -> f.expectId?.let { it.endsWith(":$n") || it.contains(":$n:") } == true }
            val negatives = fixtures.filter { f -> f.covers.any { it == n || it == "protect:$n" } && f !in positives }
            if (n == "contact") {
                // A structural class: one positive and one non-contact case.
                assertThat(fixtures.count { "protect:contact" in it.covers }).isAtLeast(2)
                continue
            }
            // The shipped gambling family has no active phrase: it has a documented negative fixture and an overlay test.
            if (n != "gambling") assertThat(positives).isNotEmpty()
            if (n != "code") assertThat(negatives).isNotEmpty()
        }
        assertThat(fixtures.any { "gambling" in it.covers }).isTrue()
    }

    @Test
    fun everyDecisionStepIsExercised() {
        val steps = fixtures.map { it.step }.toSet()
        assertThat(steps).containsAtLeast("0b", "1", "2", "3", "4", "5", "6", "7")
    }

    @Test
    fun everySettingIsExercisedInBothPositions() {
        fun used(
            key: String,
            value: String,
        ) = fixtures.any { it.settings[key] == value }
        assertThat(used("state_broadcast", "OK")).isTrue()
        assertThat(used("state_broadcast", "SPAM")).isTrue()
        assertThat(fixtures.any { f -> "state_broadcast" !in f.settings && f.expectId == "ir:promo:state-broadcast" }).isTrue()
        assertThat(used("footer_number_senders", "off")).isTrue()
        assertThat(
            fixtures.any { f ->
                "footer_number_senders" !in f.settings && f.expectId == "ir:family:marketing" &&
                    f.covers == listOf("marketing")
            },
        ).isTrue()
        assertThat(used("political_rally_outcome", "promotions")).isTrue()
        assertThat(used("political_rally_outcome", "spam")).isTrue()
        assertThat(used("charity_appeal_outcome", "promotions")).isTrue()
        assertThat(fixtures.any { f -> f.expectId == "ir:family:charity-religious" && "charity_appeal_outcome" !in f.settings }).isTrue()
    }

    @Test
    fun everyLevelAndOverrideIsExercised() {
        assertThat(fixtures.map { it.level }.toSet()).containsExactly("NORMAL", "STRICT", "LENIENT")
        assertThat(fixtures.map { it.spamOverride }.toSet()).containsExactly("NONE", "NEVER", "ALWAYS")
    }

    @Test
    fun noPhoneNumberOutsideTheFakeRanges() {
        val phone = Regex("(?<![0-9])(?:\\+?98|0)9[0-9]{9}(?![0-9])")
        for (f in fixtures) {
            for (s in listOf(f.sender, f.body)) {
                for (m in phone.findAll(s)) assertThat(m.value.takeLast(9)).startsWith("00000")
            }
        }
    }

    @Test
    fun perMessageTimeOverTheFixturesIsLogged() {
        pack.compileAll()
        val analyser = IranAnalyser(pack)
        for (round in 0 until 2) for (f in fixtures) IranDecisionFixtures.run(analyser, pack, f)
        val times = LongArray(fixtures.size)
        for ((i, f) in fixtures.withIndex()) {
            val t0 = System.nanoTime()
            IranDecisionFixtures.run(analyser, pack, f)
            times[i] = System.nanoTime() - t0
        }
        val mean = times.average() / 1_000_000.0
        val worst = times.max() / 1_000_000.0
        println("IRAN_DECIDER_FIXTURE_TIME n=${fixtures.size} meanMs=$mean worstMs=$worst")
        assertThat(worst).isLessThan(50.0)
    }
}
