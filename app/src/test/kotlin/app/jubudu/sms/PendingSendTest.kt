package app.jubudu.sms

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
        marker: String? = PendingSend.MARKER,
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
        matchedRuleId = marker,
    )

    @Test
    fun `a marked scheduled outgoing row is pending, whatever the clock says`() {
        assertThat(PendingSend.isPending(row(at = 10_000L))).isTrue()
        // Overdue, or hours away after a clock change: still the same pending send.
        assertThat(PendingSend.isPending(row(at = 0L))).isTrue()
        assertThat(PendingSend.isPending(row(at = 99_999_999_999L))).isTrue()
    }

    @Test
    fun `a message planned a few seconds ahead, or overdue, is a scheduled message not a pending send`() {
        assertThat(PendingSend.isPending(row(at = 20_000L, marker = null))).isFalse()
        assertThat(PendingSend.isPending(row(at = 1L, marker = null))).isFalse()
    }

    @Test
    fun `a sent row, an incoming row and nothing are not pending`() {
        assertThat(PendingSend.isPending(row(status = DeliveryStatus.SENDING))).isFalse()
        assertThat(PendingSend.isPending(row(status = DeliveryStatus.FAILED))).isFalse()
        assertThat(PendingSend.isPending(row(outgoing = false))).isFalse()
        assertThat(PendingSend.isPending(null)).isFalse()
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
