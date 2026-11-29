package app.jubudu.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Remembers a provider SMS row the user deleted in this app, so a later import cannot
 * bring it back. Added in schema v25 for the delete guard; nothing writes it yet.
 */
@Entity(tableName = "provider_tombstones")
data class ProviderTombstoneEntity(
    @PrimaryKey val systemSmsId: Long,
    val bodyHash: Long,
    val timestamp: Long,
    val deletedAt: Long,
)
