package app.jubudu.domain.iranrules

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/** JVM half of "every pattern of the pack compiles"; the Android half is PackPatternsAndroidTest. */
class IranPackCompileTest {
    @get:Rule
    val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    @Test
    fun everyPatternOfThePackCompilesOnTheJvm() {
        val regexes = IranPackTestSupport.allRegexes()
        assertThat(regexes.size).isGreaterThan(500)
        for (regex in regexes) {
            assertWithMessage("pattern %s", regex).that(runCatching { PhraseCompiler.toPattern(regex) }.exceptionOrNull()).isNull()
        }
    }

    @Test
    fun everyPatternFollowsTheRegexPolicy() {
        for (regex in IranPackTestSupport.allRegexes()) {
            for (bad in listOf("\\d", "\\w", "\\b", "\\s", "\\D", "\\W", "\\B", "\\S", "(?i", "\\p{IsArabic}")) {
                assertWithMessage("pattern %s", regex).that(regex).doesNotContain(bad)
            }
            for (m in Regex("\\(\\?<[!=]").findAll(regex)) {
                val inner = lookbehindBody(regex, m.range.last + 1).replace(Regex("\\\\."), "").replace(Regex("\\[[^\\]]*\\]"), "")
                assertWithMessage("lookbehind of %s", regex).that(inner).doesNotContainMatch("[*+]|\\{[0-9]+,\\}")
            }
        }
    }

    private fun lookbehindBody(
        regex: String,
        start: Int,
    ): String {
        var depth = 1
        var i = start
        while (i < regex.length && depth > 0) {
            when (regex[i]) {
                '\\' -> i++
                '(' -> depth++
                ')' -> depth--
            }
            i++
        }
        return regex.substring(start, i - 1)
    }
}
