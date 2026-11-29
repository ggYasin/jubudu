package app.jubudu.testing

import java.io.File

/**
 * The default-locale (English) string resource files, for convention tests
 * that read them as text and assert a string's name or value.
 *
 * Which file a string sits in is not part of any contract - its NAME is - so
 * tests should read [translated] (every `strings*.xml` except the
 * no-translate file, per-feature files included) and assert on names and
 * values, reaching for one file only when the test is about that file's rule.
 */
object DefaultStrings {
    /** `app/src/main/res/values`, whether the JVM runs from the module or the repo root. */
    val valuesDir: File =
        listOf("src/main/res/values", "app/src/main/res/values")
            .map(::File)
            .first { it.isDirectory }

    /** `strings.xml` - the general user-facing strings. */
    val ui: String get() = file("strings.xml").readText()

    /** `strings_platform.xml` - text Android's own UI shows (channels, shortcuts, delivery status). */
    val platform: String get() = file("strings_platform.xml").readText()

    /** `strings_notranslate.xml` - the product name and URLs; every entry is `translatable="false"`. */
    val noTranslate: String get() = file("strings_notranslate.xml").readText()

    /** All default-locale strings except strings_notranslate.xml (any strings*.xml, including per-feature files) as one text, for "this string exists" assertions. */
    val translated: String
        get() =
            valuesDir
                .listFiles { f: File ->
                    f.name.startsWith("strings") && f.extension == "xml" && f.name != "strings_notranslate.xml"
                }!!
                .sortedBy { it.name }
                .joinToString("") { it.readText() }

    fun file(name: String): File = File(valuesDir, name)
}
