package app.jubudu.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.Locale

/**
 * F13: tapping a time label flips the displayed date between the two calendars; off, the tap is inert. The label sits
 * inside a parent with its own `combinedClickable`, like the message bubble, so these tests prove the gestures do not
 * fight: a tap flips the calendar only, a long press that starts on the label reaches the PARENT's long-press handler
 * and does not flip.
 */
@OptIn(ExperimentalFoundationApi::class)
@RunWith(RobolectricTestRunner::class)
class CalendarSwitchTapTest {
    @get:Rule
    val compose = createComposeRule()

    private val date = LocalDate.of(2025, 3, 21)

    private var parentClicks = 0
    private var parentLongClicks = 0

    private fun setContent(tapEnabled: Boolean) {
        parentClicks = 0
        parentLongClicks = 0
        compose.setContent {
            var system by remember { mutableStateOf(CalendarSystem.GREGORIAN) }
            val flip = { system = AppCalendar.toggled(system) }
            // The parent plays the bubble: its own tap and long press, plus the accessibility action.
            Column(
                Modifier
                    .testTag("bubble")
                    .calendarSwitchAction(tapEnabled, flip)
                    .combinedClickable(onClick = { parentClicks++ }, onLongClick = { parentLongClicks++ }),
            ) {
                Text(
                    text = AppCalendar.dayMonthYear(date, CalendarStyle(system), Locale.ENGLISH),
                    modifier =
                        Modifier
                            .testTag("time")
                            .calendarSwitchTap(tapEnabled, flip, onLongPress = { parentLongClicks++ }),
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
        compose.onNodeWithTag("time", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("time", useUnmergedTree = true).assertTextEquals("21 Mar 2025")
    }

    @Test
    fun `a tap on the time flips the calendar and does not trigger the parent tap`() {
        setContent(tapEnabled = true)
        compose.onNodeWithTag("time").performClick()
        compose.onNodeWithTag("time").assertTextEquals("1 Farvardin 1404")
        assertThat(parentClicks).isEqualTo(0)
    }

    @Test
    fun `a long press starting on the time reaches the parent long press and does not flip`() {
        setContent(tapEnabled = true)
        compose.onNodeWithTag("time").performTouchInput { longClick() }
        assertThat(parentLongClicks).isEqualTo(1)
        compose.onNodeWithTag("time").assertTextEquals("21 Mar 2025")
        assertThat(parentClicks).isEqualTo(0)
    }

    @Test
    fun `with the tap switch off a long press on the time still reaches the parent`() {
        setContent(tapEnabled = false)
        compose.onNodeWithTag("time", useUnmergedTree = true).performTouchInput { longClick() }
        assertThat(parentLongClicks).isEqualTo(1)
        compose.onNodeWithTag("time", useUnmergedTree = true).assertTextEquals("21 Mar 2025")
    }

    @Test
    fun `the bubble exposes Switch calendar as a custom accessibility action that flips the date`() {
        setContent(tapEnabled = true)
        val actions = compose.onNodeWithTag("bubble").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val switch = actions.single { it.label == "Switch calendar" }
        compose.runOnIdle { assertThat(switch.action()).isTrue() }
        compose.onNodeWithTag("time").assertTextEquals("1 Farvardin 1404")
    }

    @Test
    fun `with the tap switch off there is no custom action`() {
        setContent(tapEnabled = false)
        assertThat(
            compose
                .onNodeWithTag("bubble")
                .fetchSemanticsNode()
                .config
                .contains(SemanticsActions.CustomActions),
        ).isFalse()
    }
}
