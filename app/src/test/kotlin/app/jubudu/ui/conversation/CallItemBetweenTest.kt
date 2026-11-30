package app.jubudu.ui.conversation

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Missed-call rows interleave with messages by time (newest first list). */
class CallItemBetweenTest {
    private fun msg(
        id: Long,
        ts: Long,
    ) = ConversationItem(id = id, body = "m", timestamp = ts, outgoing = false)

    private val call = CallRow(count = 2, timestamp = 150, timeLabel = "17:06")

    @Test
    fun rowLandsBetweenTheNewerAndTheOlderMessage() {
        val newer = msg(2, 200)
        val older = msg(1, 100)
        assertThat(callItemBetween(listOf(call), newer, older)?.callRows).containsExactly(call)
        assertThat(callItemBetween(listOf(call), null, newer)).isNull()
        assertThat(callItemBetween(listOf(call), older, null)).isNull()
    }

    @Test
    fun edgesTakeRowsNewerOrOlderThanEveryMessage() {
        val only = msg(1, 100)
        assertThat(callItemBetween(listOf(call), null, msg(1, 100))?.callRows).containsExactly(call)
        assertThat(callItemBetween(listOf(call), msg(1, 200), null)?.callRows).containsExactly(call)
        val atStart = callItemBetween(listOf(call), null, only)!!
        val atEnd = callItemBetween(listOf(call.copy(timestamp = 50)), only, null)!!
        assertThat(atStart.id).isNotEqualTo(atEnd.id)
        assertThat(atStart.id).isLessThan(0L)
    }
}
