package app.jubudu.testing

import java.io.File

/**
 * The settings screen's source is split across one shell, one shared-rows
 * file and one file per settings section (`SettingsSection<Name>.kt`). The
 * convention tests that used to read the single `SettingsScreen.kt` read
 * every one of them through here, so splitting (or adding a section file)
 * never shrinks what they cover.
 */
object SettingsScreenSources {
    private val settingsDir =
        File(
            listOf("src/main/kotlin/app/jubudu", "app/src/main/kotlin/app/jubudu").first { File(it).isDirectory },
            "ui/settings",
        )

    /** The shell first, then the shared rows, then the section files in name order. */
    fun files(): List<File> {
        val sections =
            settingsDir
                .listFiles { f -> f.name.startsWith("SettingsSection") && f.name.endsWith(".kt") }
                .orEmpty()
                .sortedBy { it.name }
        val files = listOf(File(settingsDir, "SettingsScreen.kt"), File(settingsDir, "SettingsRows.kt")) + sections
        check(files.all { it.isFile } && sections.size >= SECTION_FILE_COUNT) { "settings screen sources not found" }
        return files
    }

    /** All settings screen source files concatenated. */
    fun text(): String = files().joinToString("\n") { it.readText() }

    /** The text between [start] and [end]; FAILS if either marker is missing (no silent run-to-end). */
    fun between(
        text: String,
        start: String,
        end: String,
    ): String {
        val from = text.indexOf(start)
        check(from >= 0) { "start marker not found: $start" }
        val to = text.indexOf(end, from + start.length)
        check(to >= 0) { "end marker not found after start: $end" }
        return text.substring(from + start.length, to)
    }

    private const val SECTION_FILE_COUNT = 13
}
