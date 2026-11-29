package app.jubudu.ui.conversation

import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PendingSendTest {
    private fun row(
        status: DeliveryStatus? = DeliveryStatus.SCHEDULED,
        at: Long? = 10_000L,
        outgoing: Boolean = true,
    ) = MessageEntity(
        threadId = 1L,
        sender = "+989000000001",
        normalizedSender = "9000000001",
        body = "invented text",
        timestamp = 1L,
        isRead = true,
        category = Category.PERSONAL,
        isOutgoing = outgoing,
        deliveryStatus = status,
        scheduledAt = at,
    )

    @Test
    fun `a scheduled outgoing row within the longest delay is pending`() {
        assertThat(PendingSend.isPending(row(at = 10_000L), nowMs = 5_000L)).isTrue()
        // A little late (alarm skew) still reads as pending until it flips to Sending.
        assertThat(PendingSend.isPending(row(at = 10_000L), nowMs = 12_000L)).isTrue()
    }

    @Test
    fun `a planned schedule far ahead, a sent row and an incoming row are not pending`() {
        assertThat(PendingSend.isPending(row(at = 3_600_000L), nowMs = 0L)).isFalse()
        assertThat(PendingSend.isPending(row(status = DeliveryStatus.SENDING), nowMs = 5_000L)).isFalse()
        assertThat(PendingSend.isPending(row(outgoing = false), nowMs = 5_000L)).isFalse()
        assertThat(PendingSend.isPending(null, nowMs = 5_000L)).isFalse()
    }

    @Test
    fun `seconds left round up and never go below zero`() {
        assertThat(PendingSend.secondsLeft(10_000L, 5_001L)).isEqualTo(5)
        assertThat(PendingSend.secondsLeft(10_000L, 9_999L)).isEqualTo(1)
        assertThat(PendingSend.secondsLeft(10_000L, 20_000L)).isEqualTo(0)
    }

    @Test
    fun `the bar fills from empty to full over the delay and stays inside 0 to 1`() {
        assertThat(PendingSend.progress(10_000L, 0L, 10_000L)).isEqualTo(0f)
        assertThat(PendingSend.progress(10_000L, 5_000L, 10_000L)).isEqualTo(0.5f)
        assertThat(PendingSend.progress(10_000L, 10_000L, 10_000L)).isEqualTo(1f)
        assertThat(PendingSend.progress(10_000L, 30_000L, 10_000L)).isEqualTo(1f)
        // A delay shortened after sending must not give negative progress.
        assertThat(PendingSend.progress(40_000L, 0L, 3_000L)).isEqualTo(0f)
    }
}
