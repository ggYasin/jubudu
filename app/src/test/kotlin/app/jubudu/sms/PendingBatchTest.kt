package app.jubudu.sms

import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PendingBatchTest {
    private fun row(
        id: Long,
        at: Long?,
        marker: String? = PendingSend.MARKER,
        status: DeliveryStatus = DeliveryStatus.SCHEDULED,
        outgoing: Boolean = true,
    ) = MessageEntity(
        id = id,
        threadId = 1,
        sender = "09120000000",
        normalizedSender = "+989120000000",
        body = "m$id",
        timestamp = at ?: 0L,
        category = Category.PERSONAL,
        isOutgoing = outgoing,
        deliveryStatus = status,
        scheduledAt = at,
        matchedRuleId = marker,
    )

    @Test
    fun noPendingRowsIsNoBatch() {
        assertThat(PendingBatch.of(emptyList())).isNull()
        assertThat(PendingBatch.of(listOf(row(1, 100, marker = null)))).isNull()
    }

    @Test
    fun userScheduledAndSentRowsAreNotInTheBatch() {
        val batch =
            PendingBatch.of(
                listOf(
                    row(1, 100),
                    row(2, 50, marker = null),
                    row(3, 70, status = DeliveryStatus.SENT),
                ),
            )
        assertThat(batch).isEqualTo(PendingBatch(listOf(1L), 100L))
    }

    @Test
    fun batchIsInFireOrderAndEndsAtTheLastFireTime() {
        val batch = PendingBatch.of(listOf(row(5, 300), row(2, 100), row(9, 300), row(4, 200)))!!
        assertThat(batch.ids).containsExactly(2L, 4L, 5L, 9L).inOrder()
        assertThat(batch.fireAtMs).isEqualTo(300L)
        assertThat(batch.lastId).isEqualTo(9L)
    }

    @Test
    fun undoRestoresCancelledTextsOldestFirstOnePerLine() {
        assertThat(PendingBatch.restoredText(listOf("first", "second"))).isEqualTo("first\nsecond")
    }

    @Test
    fun undoThatCancelledNothingRestoresNothing() {
        assertThat(PendingBatch.restoredText(emptyList())).isNull()
        assertThat(PendingBatch.restoredText(listOf(" "))).isNull()
    }
}
