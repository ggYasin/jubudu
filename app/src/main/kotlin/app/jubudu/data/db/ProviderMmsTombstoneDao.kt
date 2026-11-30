package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.jubudu.data.repository.SqliteChunker

@Dao
abstract class ProviderMmsTombstoneDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(rows: List<ProviderMmsTombstoneEntity>)

    @Query("SELECT * FROM provider_mms_tombstones WHERE systemMmsId IN (:ids)")
    protected abstract suspend fun byIdsChunk(ids: List<Long>): List<ProviderMmsTombstoneEntity>

    /** The tombstones for [ids] (chunk-safe). */
    suspend fun byIds(ids: List<Long>): List<ProviderMmsTombstoneEntity> = SqliteChunker.chunk(ids).flatMap { byIdsChunk(it) }

    @Query("SELECT MAX(systemMmsId) FROM provider_mms_tombstones")
    abstract suspend fun maxSystemMmsId(): Long?

    @Query("DELETE FROM provider_mms_tombstones WHERE systemMmsId IN (:ids)")
    protected abstract suspend fun deleteChunk(ids: List<Long>)

    suspend fun deleteByIds(ids: List<Long>) {
        SqliteChunker.chunk(ids).forEach { deleteChunk(it) }
    }

    @Query("SELECT COUNT(*) FROM provider_mms_tombstones")
    abstract suspend fun count(): Int

    /** One bounded page of tombstone ids in id order (the periodic prune walks the table page by page). */
    @Query("SELECT systemMmsId FROM provider_mms_tombstones ORDER BY systemMmsId LIMIT :limit OFFSET :offset")
    abstract suspend fun idsPage(
        limit: Int,
        offset: Int,
    ): List<Long>
}
