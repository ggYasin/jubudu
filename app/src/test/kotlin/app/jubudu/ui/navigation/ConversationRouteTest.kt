package app.jubudu.ui.navigation

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ConversationRouteTest {
    @Test
    fun `the conversation route carries the focus flag, off by default`() {
        assertThat(Routes.conversation(7)).isEqualTo("conversation/7?messageId=-1&focusComposer=false")
        assertThat(Routes.conversation(7, focusComposer = true)).endsWith("focusComposer=true")
        assertThat(Routes.CONVERSATION).contains("focusComposer={focusComposer}")
    }
}
