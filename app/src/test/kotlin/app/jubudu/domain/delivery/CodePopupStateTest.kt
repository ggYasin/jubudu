package app.jubudu.domain.delivery

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CodePopupStateTest {
    private fun card(code: String) = CodePopupCard(messageId = 1, threadId = 2, sender = "Bank", code = code)

    @Test
    fun `show makes the card current and returns nothing replaced`() {
        val state = CodePopupState(timeoutMs = 1_000)
        assertThat(state.show(card("111111"), nowMs = 0)).isNull()
        assertThat(state.current?.code).isEqualTo("111111")
        assertThat(state.remainingMs(400)).isEqualTo(600)
    }

    @Test
    fun `a new code replaces the card and restarts the timer`() {
        val state = CodePopupState(timeoutMs = 1_000)
        state.show(card("111111"), nowMs = 0)
        val replaced = state.show(card("222222"), nowMs = 800)
        assertThat(replaced?.code).isEqualTo("111111")
        assertThat(state.current?.code).isEqualTo("222222")
        assertThat(state.expireIfDue(1_200)).isFalse()
        assertThat(state.expireIfDue(1_800)).isTrue()
        assertThat(state.current).isNull()
    }

    @Test
    fun `the card closes after the timeout and not before`() {
        val state = CodePopupState(timeoutMs = 1_000)
        state.show(card("111111"), nowMs = 0)
        assertThat(state.expireIfDue(999)).isFalse()
        assertThat(state.expireIfDue(1_000)).isTrue()
        assertThat(state.remainingMs(1_000)).isEqualTo(0)
    }

    @Test
    fun `dismiss closes the card and expire does nothing afterwards`() {
        val state = CodePopupState()
        state.show(card("111111"), nowMs = 0)
        state.dismiss()
        assertThat(state.current).isNull()
        assertThat(state.expireIfDue(CodePopupState.AUTO_DISMISS_MS + 1)).isFalse()
    }

    @Test
    fun `default timeout is thirty seconds`() {
        assertThat(CodePopupState.AUTO_DISMISS_MS).isEqualTo(30_000)
    }
}
