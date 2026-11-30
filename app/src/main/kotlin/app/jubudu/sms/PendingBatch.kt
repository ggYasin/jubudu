package app.jubudu.sms

import app.jubudu.data.db.MessageEntity

/**
 * F20, Textra-style: the delayed sends of ONE conversation still waiting
 * out their delay, as one batch. The composer shows one fill and one Undo
 * for the batch: Undo cancels every row it still can and puts their texts
 * back into the field; Send now sends the batch in fire order.
 *
 * [ids] are in fire order (not-before time, then id); [fireAtMs] is the
 * not-before time of the LAST row - when the whole batch will have gone.
 */
data class PendingBatch(
    val ids: List<Long>,
    val fireAtMs: Long,
) {
    /** The row whose "send now" sends the whole batch (the scheduler sends earlier rows first). */
    val lastId: Long get() = ids.last()

    companion object {
        private val fireOrder = compareBy<MessageEntity>({ it.scheduledAt ?: Long.MAX_VALUE }, { it.id })

        /** The batch of [rows] that are pending delayed sends, or null when there is none. */
        fun of(rows: List<MessageEntity>): PendingBatch? {
            val pending = rows.filter(PendingSend::isPending).sortedWith(fireOrder)
            if (pending.isEmpty()) return null
            return PendingBatch(pending.map { it.id }, pending.last().scheduledAt ?: 0L)
        }

        /**
         * The text Undo puts back into the field: the texts whose cancel WON,
         * oldest first, one per line. Null when nothing was cancelled (every
         * row had already gone - restoring would duplicate a sent message).
         */
        fun restoredText(cancelledInFireOrder: List<String>): String? =
            cancelledInFireOrder
                .filter { it.isNotBlank() }
                .joinToString("\n")
                .ifBlank { null }
    }
}
