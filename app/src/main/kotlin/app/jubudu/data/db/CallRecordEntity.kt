package app.jubudu.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One missed call read from an operator's missed-call notice (F12). Derived data: it is re-derived from the source
 * message whenever that message is ingested, imported or re-sorted, so it is not part of the backup.
 */
@Entity(
    tableName = "call_records",
    indices = [Index("sourceMessageId"), Index("callerKey")],
)
data class CallRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The caller's sender key ([app.jubudu.domain.model.SenderNormalizer.normalize] of the printed number). */
    val callerKey: String,
    /** The call time written in the notice (not the arrival time of the SMS). */
    val callTime: Long,
    val count: Int,
    /** The notice message this record was read from. */
    val sourceMessageId: Long,
)
