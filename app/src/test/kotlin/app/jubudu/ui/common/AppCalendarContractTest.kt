package app.jubudu.ui.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Source-level contract for F13: calendar DATES are formatted in one place, `ui/common/AppCalendar.kt` (the date
 * counterpart of `ClockFormatContractTest`, which pins clocks to `ClockFormat`). The whole of `src/main/kotlin` is
 * scanned, so a future `widget/` or `shortcuts/` formatter is seen too. Only the formatter, `ClockFormat` (whose
 * patterns are checked below to hold no date field) and an explicit allow-list of machine formats and parsers are
 * exempt. Every platform way to render a Gregorian date is forbidden elsewhere: date patterns (literal or not),
 * `SimpleDateFormat`, localized and ISO date formatters, `DateFormat.getDateInstance` and friends, `DateUtils`,
 * `%t` conversions and month or weekday `getDisplayName`.
 */
class AppCalendarContractTest {
    private val root = File("src/main/kotlin/app/jubudu")

    private val formatter = "ui/common/AppCalendar.kt"
    private val clocks = "ui/common/ClockFormat.kt"

    /** Machine formats and parsers: never shown to the user as a calendar date (each with its reason). */
    private val allowList =
        mapOf(
            "diagnostics/DiagBuffer.kt" to "UTC log stamp for the diagnostics buffer",
            "diagnostics/DiagnosticReport.kt" to "UTC file name stem of the exported report",
            "data/backup/BackupFileNames.kt" to "backup file name stamp",
            "domain/parser/ReminderParser.kt" to "parses dates inside messages, shows nothing",
        )

    private fun sources(): Map<String, String> =
        root
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(root).path to it.readText() }

    private fun scanned() = sources().filterKeys { it != formatter && it != clocks && it !in allowList }

    /** A pattern literal containing a date field letter (y, M, d, E, L, u, Q) outside quotes. */
    private val datePattern = Regex("""ofPattern\("([^"]*)"""")

    private fun hasDateField(pattern: String): Boolean = pattern.replace(Regex("'[^']*'"), "").any { it in "yMdELuQ" }

    private val forbidden =
        listOf(
            "SimpleDateFormat" to Regex("""SimpleDateFormat"""),
            "non-literal ofPattern" to Regex("""ofPattern\((?!")"""),
            "ofLocalized*" to Regex("""ofLocalized"""),
            "ISO_(LOCAL_)?DATE" to Regex("""ISO_(LOCAL_|OFFSET_)?DATE"""),
            "DateFormat.get*Instance / get*DateFormat" to
                Regex("""getDateInstance|getDateTimeInstance|getMediumDateFormat|getLongDateFormat|getDateFormat\("""),
            "DateUtils" to Regex("""DateUtils\.(formatDateTime|getRelativeTimeSpanString|formatDateRange|formatSameDayTime)"""),
            "%t conversion" to Regex("""%[0-9$<]*t[A-Za-z]"""),
            "getDisplayName" to Regex("""getDisplayName"""),
        )

    @Test
    fun `no date pattern and no platform date formatter outside the formatter`() {
        val offenders = mutableListOf<String>()
        for ((path, text) in scanned()) {
            if (datePattern.findAll(text).any { hasDateField(it.groupValues[1]) }) offenders += "$path: date pattern"
            for ((name, regex) in forbidden) if (regex.containsMatchIn(text)) offenders += "$path: $name"
        }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the allow-list names files that exist`() {
        for (path in allowList.keys) assertThat(File(root, path).isFile).isTrue()
    }

    @Test
    fun `ClockFormat patterns hold clock fields only`() {
        val text = File(root, clocks).readText()
        val patterns = datePattern.findAll(text).map { it.groupValues[1] }.toList()
        assertThat(patterns).isNotEmpty()
        for (p in patterns) assertThat(hasDateField(p)).isFalse()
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
        assertThat(conversation).contains("Modifier.calendarSwitchTap(dateTap, onDateTap, onLongPress = onLongClick)")
        assertThat(conversation).contains(".calendarSwitchAction(dateTap, onDateTap)")
        // Selection mode keeps its tap: the switch is off while selecting.
        assertThat(conversation).contains("val dateTap = dateTapEnabled && !selectionActive")
    }
}
