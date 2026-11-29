package app.jubudu.ui.settings

import app.jubudu.testing.SettingsScreenSources
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * The settings rows and dialogs are dispatched by per-section source files
 * (`SettingsSection<Name>.kt`), so the compiler no longer proves that every
 * [SettingsItem] and [SettingsDialog] has a branch: a missing row branch
 * crashes the whole Settings screen at run time (`else -> error`), a missing
 * dialog branch makes a tap do nothing. This test reads the sources and
 * pins that wiring.
 */
class SettingsDispatchCoverageTest {
    private val files = SettingsScreenSources.files()
    private val sectionFiles = files.filter { it.name.startsWith("SettingsSection") }
    private val dialogsHeader = Regex("""fun SettingsContext\.(\w+Dialogs)\(which: SettingsDialog\) \{""")

    private fun fileName(section: SettingsSection): String {
        val name = section.name.lowercase().replaceFirstChar { it.uppercase() }
        return "SettingsSection$name.kt"
    }

    private fun occurrences(
        text: String,
        marker: String,
    ) = Regex(Regex.escape(marker)).findAll(text).count()

    @Test
    fun `every settings item has exactly one row branch, in the file of its own section`() {
        for (item in SettingsItem.entries) {
            val marker = "SettingsItem.${item.name} -> {"
            val holders = files.filter { occurrences(it.readText(), marker) > 0 }
            assertWithMessage("$marker must appear in exactly one file").that(holders.map { it.name }).hasSize(1)
            val file = holders.single()
            assertWithMessage("$marker must be in the file of section ${item.section}")
                .that(file.name)
                .isEqualTo(fileName(item.section))
            val text = file.readText()
            assertThat(occurrences(text, marker)).isEqualTo(1)
            val dialogsAt = text.indexOf("Dialogs(which: SettingsDialog)")
            assertWithMessage("$marker must be in the row builder, not a dialog function")
                .that(dialogsAt < 0 || text.indexOf(marker) < dialogsAt)
                .isTrue()
        }
    }

    @Test
    fun `every settings dialog has exactly one branch inside a section Dialogs function`() {
        for (dialog in SettingsDialog.entries) {
            val marker = "SettingsDialog.${dialog.name} -> {"
            val holders = files.filter { occurrences(it.readText(), marker) > 0 }
            assertWithMessage("$marker must appear in exactly one file").that(holders.map { it.name }).hasSize(1)
            val text = holders.single().readText()
            assertThat(occurrences(text, marker)).isEqualTo(1)
            val header = dialogsHeader.find(text)
            assertWithMessage("$marker must be inside a Dialogs function").that(header).isNotNull()
            assertWithMessage("$marker must come after the Dialogs header")
                .that(text.indexOf(marker))
                .isGreaterThan(header!!.range.first)
        }
    }

    @Test
    fun `every section Dialogs function is called from the shell`() {
        val shell = File(files.first().parentFile, "SettingsScreen.kt").readText()
        val names = sectionFiles.flatMap { f -> dialogsHeader.findAll(f.readText()).map { it.groupValues[1] }.toList() }
        assertThat(names).isNotEmpty()
        for (name in names) {
            assertWithMessage("$name must be called as ui.$name(which) in SettingsScreen.kt")
                .that(shell)
                .contains("ui.$name(which)")
        }
    }

    @Test
    fun `every section is dispatched and every section file belongs to a section`() {
        val rows = File(files.first().parentFile, "SettingsRows.kt").readText()
        for (section in SettingsSection.entries) {
            val sectionText = File(files.first().parentFile, fileName(section)).readText()
            assertWithMessage("section $section must have a row function")
                .that(sectionText)
                .contains("fun SettingsContext.${section.name.lowercase()}Row(")
            assertThat(rows).contains("SettingsSection.${section.name} -> {")
            assertThat(rows).contains("${section.name.lowercase()}Row(item, section, title)")
        }
        assertThat(sectionFiles.map { it.name }).containsExactlyElementsIn(SettingsSection.entries.map { fileName(it) })
    }
}
