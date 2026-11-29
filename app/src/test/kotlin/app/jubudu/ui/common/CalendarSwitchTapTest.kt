package app.jubudu.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.Locale

/** F13: tapping a time label flips the displayed date between the two calendars; off, the tap is inert. */
@RunWith(RobolectricTestRunner::class)
class CalendarSwitchTapTest {
    @get:Rule
    val compose = createComposeRule()

    private val date = LocalDate.of(2025, 3, 21)

    private fun setContent(tapEnabled: Boolean) {
        compose.setContent {
            var system by remember { mutableStateOf(CalendarSystem.GREGORIAN) }
            Column {
                Text(
                    text = AppCalendar.dayMonthYear(date, CalendarStyle(system), Locale.ENGLISH),
                    modifier =
                        Modifier
                            .testTag("time")
                            .calendarSwitchTap(tapEnabled) { system = AppCalendar.toggled(system) },
                )
            }
        }
    }

    @Test
    fun `tapping the time flips the date to Shamsi and back`() {
        setContent(tapEnabled = true)
        compose.onNodeWithTag("time").assertTextEquals("21 Mar 2025")
        compose.onNodeWithTag("time").performClick()
        compose.onNodeWithTag("time").assertTextEquals("1 Farvardin 1404")
        compose.onNodeWithTag("time").performClick()
        compose.onNodeWithTag("time").assertTextEquals("21 Mar 2025")
    }

    @Test
    fun `with the tap switch off tapping does nothing`() {
        setContent(tapEnabled = false)
        compose.onNodeWithTag("time").performClick()
        compose.onNodeWithTag("time").assertTextEquals("21 Mar 2025")
    }
}
