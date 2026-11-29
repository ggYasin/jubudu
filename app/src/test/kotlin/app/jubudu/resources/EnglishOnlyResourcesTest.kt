package app.jubudu.resources

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/** Jubudu ships English only: no locale-qualified resource folders, and every string file is covered by the string checks. */
class EnglishOnlyResourcesTest {
    private val resDirs: List<File> =
        listOf("src/main/res", "app/src/main/res", "src/debug/res", "app/src/debug/res")
            .map(::File)
            .filter { it.isDirectory }

    private val mainRes: File = resDirs.first { it.path.endsWith("main/res") }

    /** A folder qualifier is a language when it is a `b+` tag or a 2-3 letter code that is not a known non-language one. */
    private fun isLanguageFolder(name: String): Boolean =
        name.split("-").drop(1).any { it.startsWith("b+") || (Regex("[a-z]{2,3}").matches(it) && it !in NON_LANGUAGE) }

    @Test
    fun `no locale-qualified resource folder exists`() {
        val offenders =
            resDirs
                .flatMap { dir -> dir.listFiles { f: File -> f.isDirectory }.orEmpty().toList() }
                .filter { isLanguageFolder(it.name) }
                .map { it.path }
        assertWithMessage("Jubudu ships English only; remove these folders").that(offenders).isEmpty()
    }

    @Test
    fun `the language folder detector flags languages and not other qualifiers`() {
        for (n in listOf("values-de", "values-hi", "values-b+hi+Latn", "values-pt-rBR", "values-night-de")) {
            assertThat(isLanguageFolder(n)).isTrue()
        }
        val others = listOf("values", "values-night", "values-v31", "values-sw600dp", "values-land", "values-w480dp")
        for (n in others + listOf("drawable-xxhdpi", "drawable-nodpi", "mipmap-anydpi-v26", "values-car", "values-ldrtl")) {
            assertThat(isLanguageFolder(n)).isFalse()
        }
    }

    @Test
    fun `the default locale is declared as en-US`() {
        val props = File(mainRes, "resources.properties").readText()
        assertThat(props.lines().map { it.trim() }).contains("unqualifiedResLocale=en-US")
    }

    @Test
    fun `every file holding string resources under values is named strings star xml`() {
        val offenders =
            File(mainRes, "values")
                .listFiles { f: File -> f.extension == "xml" }
                .orEmpty()
                .filter { Regex("""<(string|plurals|string-array)\b""").containsMatchIn(it.readText()) }
                .map { it.name }
                .filterNot { it.startsWith("strings") }
        assertWithMessage("string resources must live in values/strings*.xml").that(offenders).isEmpty()
    }

    private companion object {
        val NON_LANGUAGE =
            setOf(
                "night",
                "notnight",
                "land",
                "port",
                "ldrtl",
                "ldltr",
                "car",
                "desk",
                "television",
                "watch",
                "round",
                "notround",
                "small",
                "normal",
                "large",
                "xlarge",
                "long",
                "notlong",
                "nodpi",
                "anydpi",
                "ldpi",
                "mdpi",
                "hdpi",
                "xhdpi",
                "xxhdpi",
                "xxxhdpi",
                "tvdpi",
                "finger",
                "nokeys",
                "keysexposed",
                "keyshidden",
                "keyssoft",
                "nonav",
                "dpad",
                "trackball",
                "wheel",
                "stylus",
                "notouch",
                "lowdr",
                "highdr",
                "widecg",
                "nowidecg",
                "appliance",
                "vrheadset",
            )
    }
}
