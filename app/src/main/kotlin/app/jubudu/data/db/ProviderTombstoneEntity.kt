package app.jubudu.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Remembers a provider SMS row the user deleted in this app, so a later import cannot
 * bring it back. Written by [app.jubudu.data.repository.MessageRepositoryImpl] whenever a
 * hard delete leaves the provider row in place (delete guard on, not the default app, or a
 * provider error); read by the import. SMS only: MMS rows are keyed by `systemMmsId`.
 */
@Entity(tableName = "provider_tombstones")
data class ProviderTombstoneEntity(
    @PrimaryKey val systemSmsId: Long,
    val bodyHash: Long,
    val timestamp: Long,
    val deletedAt: Long,
)
