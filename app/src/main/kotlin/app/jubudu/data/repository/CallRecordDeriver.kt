package app.jubudu.data.repository

import app.jubudu.data.db.CallRecordDao
import app.jubudu.data.db.CallRecordEntity
import app.jubudu.domain.missedcall.MissedCallParser

/**
 * Derives the call records of one message (F12). Idempotent per source message: the message's rows are replaced, so
 * ingesting, importing and re-sorting the same message always leave the same rows.
 */
internal object CallRecordDeriver {
    /** The records a notice [body] holds, without those whose caller is the sender itself (that notice is already a message there). */
    fun recordsFor(
        messageId: Long,
        body: String,
        normalizedSender: String,
    ): List<CallRecordEntity> {
        val notice = MissedCallParser.parse(body) ?: return emptyList()
        return notice.calls
            .map {
                CallRecordEntity(
                    callerKey = SenderNormalizer.normalize(it.callerNumber),
                    callTime = it.callTimeMillis,
                    count = it.count,
                    sourceMessageId = messageId,
                )
            }.filterNot { it.callerKey == normalizedSender || PhoneNumberKey.looselySame(it.callerKey, normalizedSender) }
    }

    /**
     * Replaces the rows of [messageId]; [active] false (spam, deleted) only clears them. [freshRow] true (a row id
     * just handed out by the AUTOINCREMENT key, which never reuses ids) skips the delete: nothing can exist yet.
     */
    suspend fun derive(
        dao: CallRecordDao,
        messageId: Long,
        body: String,
        normalizedSender: String,
        active: Boolean = true,
        freshRow: Boolean = false,
    ) {
        if (!freshRow) dao.deleteForSource(messageId)
        if (!active) return
        val rows = recordsFor(messageId, body, normalizedSender)
        if (rows.isNotEmpty()) dao.insertAll(rows)
    }
}
