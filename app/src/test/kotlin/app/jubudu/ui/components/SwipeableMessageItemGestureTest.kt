package app.jubudu.ui.components

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import app.jubudu.domain.model.SwipeAction
import app.jubudu.domain.model.SwipeDeadZone
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** F18: the master "Swipe actions" switch reaches the row component. */
@RunWith(RobolectricTestRunner::class)
class SwipeableMessageItemGestureTest {
    @get:Rule
    val compose = createComposeRule()

    private fun setRow(
        enabled: Boolean,
        received: MutableList<SwipeAction>,
    ) {
        compose.setContent {
            SwipeableMessageItem(
                startAction = SwipeAction.ARCHIVE,
                endAction = SwipeAction.DELETE,
                deadZone = SwipeDeadZone.DEFAULT,
                onAction = { received += it },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("row"),
            ) {
                Box(Modifier.fillMaxWidth().height(72.dp)) { Text("row") }
            }
        }
    }

    @Test
    fun `swipe with the master switch on triggers the configured action`() {
        val received = mutableListOf<SwipeAction>()
        setRow(enabled = true, received = received)
        compose.onNodeWithTag("row").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertThat(received).containsExactly(SwipeAction.ARCHIVE)
    }

    @Test
    fun `swipe with the master switch off triggers no action in either direction`() {
        val received = mutableListOf<SwipeAction>()
        setRow(enabled = false, received = received)
        compose.onNodeWithTag("row").performTouchInput { swipeRight() }
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertThat(received).isEmpty()
    }

    @Test
    fun `with the master switch off a parent receives the horizontal drag`() {
        var parentDrag = 0f
        compose.setContent {
            Box(
                Modifier.pointerInput(Unit) {
                    detectHorizontalDragGestures { _, dx -> parentDrag += dx }
                },
            ) {
                SwipeableMessageItem(
                    startAction = SwipeAction.ARCHIVE,
                    endAction = SwipeAction.DELETE,
                    deadZone = SwipeDeadZone.DEFAULT,
                    onAction = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth().testTag("row"),
                ) {
                    Box(Modifier.fillMaxWidth().height(72.dp)) { Text("row") }
                }
            }
        }
        compose.onNodeWithTag("row").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertThat(parentDrag).isGreaterThan(0f)
    }
}
