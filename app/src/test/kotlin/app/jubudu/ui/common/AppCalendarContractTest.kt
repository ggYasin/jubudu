package app.jubudu.ui.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Source-level contract for F13: calendar DATES are formatted in one place, `ui/common/AppCalendar.kt` (the date
 * counterpart of `ClockFormatContractTest`, which pins clocks to `ClockFormat`). In `ui/` and `notification/` no
 * other file may call `DateTimeFormatter.ofPattern` with a date pattern or touch `SimpleDateFormat`. Clock-only
 * patterns are owned by `ClockFormat` (pinned by its own test) and are exempt here. Machine formats elsewhere in the
 * app (backup file names, diagnostics, the reminder parser) live outside `ui/` and `notification/` and are untouched.
 */
class AppCalendarContractTest {
    private val root = File("src/main/kotlin/app/jubudu")

    private val formatter = "ui/common/AppCalendar.kt"
    private val clocks = "ui/common/ClockFormat.kt"

    private fun sources(): Map<String, String> =
        listOf("ui", "notification")
            .flatMap { File(root, it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
            .associate { it.relativeTo(root).path to it.readText() }

    /** A pattern literal containing a date field letter (y, M, d, E, L, u) outside quotes. */
    private val datePattern = Regex("""ofPattern\("([^"]*)"""")

    private fun hasDateField(pattern: String): Boolean = pattern.replace(Regex("'[^']*'"), "").any { it in "yMdELuQ" }

    @Test
    fun `no date pattern and no SimpleDateFormat outside the formatter`() {
        val offenders =
            sources()
                .filterKeys { it != formatter && it != clocks }
                .filter { (_, text) ->
                    "SimpleDateFormat" in text ||
                        datePattern.findAll(text).any { hasDateField(it.groupValues[1]) }
                }.keys
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the formatter owns the date patterns`() {
        val text = File(root, formatter).readText()
        for (p in listOf("EEE", "d MMM", "d MMM yyyy", "d MMMM yyyy", "MMMM yyyy", "MMM")) {
            assertThat(text).contains("""DateTimeFormatter.ofPattern("$p")""")
        }
    }

    @Test
    fun `every date surface goes through the formatter`() {
        val sites =
            mapOf(
                "ui/common/RelativeTime.kt" to "AppCalendar.",
                "ui/conversation/MessageMetadata.kt" to "AppCalendar.dayMonthYear(",
                "ui/alerts/AlertsScreen.kt" to "AppCalendar.dayMonthYear(",
                "ui/finance/AccountDetailScreen.kt" to "AppCalendar.monthYear(",
                "ui/finance/MonthlyAggregation.kt" to "AppCalendar.monthOf(",
                "notification/TransactionNotifier.kt" to "AppCalendar.dayMonth(",
            )
        for ((path, call) in sites) assertThat(File(root, path).readText()).contains(call)
    }

    @Test
    fun `the calendar is provided once at the root and the time label taps switch it`() {
        assertThat(File(root, "ui/navigation/JubuduApp.kt").readText()).contains("LocalCalendarStyle provides state.calendarStyle")
        val conversation = File(root, "ui/conversation/ConversationScreen.kt").readText()
        assertThat(conversation).contains("Modifier.calendarSwitchTap(dateTap, onDateTap)")
        // Selection mode keeps its tap: the switch is off while selecting.
        assertThat(conversation).contains("val dateTap = dateTapEnabled && !selectionActive")
    }
}
