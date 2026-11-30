package app.jubudu.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Remembers an imported MMS the user hard-deleted in this app, so a restarted MMS import
 * cannot bring it back. Jubudu never deletes from the MMS provider, so the provider row
 * always stays and the tombstone is kept for good (until a different MMS reuses the id).
 * The content key is the body hash plus the timestamp (the same fields the SMS tombstone
 * uses); the MMS import stores the provider's date unchanged as `timestamp`.
 */
@Entity(tableName = "provider_mms_tombstones")
data class ProviderMmsTombstoneEntity(
    @PrimaryKey val systemMmsId: Long,
    val bodyHash: Long,
    val timestamp: Long,
    val deletedAt: Long,
)
