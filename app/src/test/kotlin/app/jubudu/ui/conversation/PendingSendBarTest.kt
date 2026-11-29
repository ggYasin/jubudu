package app.jubudu.ui.conversation

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** F20: the pending bubble's bar, its text alternative and its two actions. */
@RunWith(RobolectricTestRunner::class)
class PendingSendBarTest {
    @get:Rule
    val compose = createComposeRule()

    private var sendNow = 0
    private var cancel = 0

    private fun show(
        secondsLeft: Int = 5,
        progress: Float = 0.5f,
    ) {
        sendNow = 0
        cancel = 0
        compose.setContent {
            PendingSendBar(secondsLeft = secondsLeft, progress = progress, onSendNow = { sendNow++ }, onCancel = { cancel++ })
        }
    }

    @Test
    fun `the bar says how many seconds are left`() {
        show(secondsLeft = 5)
        compose.onNodeWithText("Sending in 5 seconds").assertIsDisplayed()
    }

    @Test
    fun `one second left reads in the singular`() {
        show(secondsLeft = 1)
        compose.onNodeWithText("Sending in 1 second").assertIsDisplayed()
    }

    @Test
    fun `the progress bar carries the seconds left as its text alternative`() {
        show(secondsLeft = 3, progress = 0.25f)
        val nodes =
            compose
                .onAllNodesWithDescription("Sending in 3 seconds")
        assertThat(nodes).isNotEmpty()
    }

    @Test
    fun `Send now is a real button and calls its action once`() {
        show()
        compose.onNodeWithText("Send now").assertHasClickAction().performClick()
        assertThat(sendNow).isEqualTo(1)
        assertThat(cancel).isEqualTo(0)
    }

    @Test
    fun `Cancel is a real button and calls its action once`() {
        show()
        compose.onNodeWithText("Cancel").assertHasClickAction().performClick()
        assertThat(cancel).isEqualTo(1)
        assertThat(sendNow).isEqualTo(0)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithDescription(text: String) =
        onAllNodes(
            androidx.compose.ui.test.SemanticsMatcher("has description $text") { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true
            },
        ).fetchSemanticsNodes()
}
