package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.jubudu.data.repository.SqliteChunker

@Dao
abstract class ProviderTombstoneDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertAll(rows: List<ProviderTombstoneEntity>)

    @Query("SELECT systemSmsId FROM provider_tombstones WHERE systemSmsId IN (:ids)")
    protected abstract suspend fun existingChunk(ids: List<Long>): List<Long>

    /** Which of [ids] have a tombstone; split into chunks under SQLite's variable limit. */
    suspend fun existingIds(ids: List<Long>): List<Long> = SqliteChunker.chunk(ids).flatMap { existingChunk(it) }

    @Query("SELECT * FROM provider_tombstones WHERE systemSmsId IN (:ids)")
    protected abstract suspend fun byIdsChunk(ids: List<Long>): List<ProviderTombstoneEntity>

    /** The tombstones for [ids] (chunk-safe). */
    suspend fun byIds(ids: List<Long>): List<ProviderTombstoneEntity> = SqliteChunker.chunk(ids).flatMap { byIdsChunk(it) }

    @Query("SELECT MAX(systemSmsId) FROM provider_tombstones")
    abstract suspend fun maxSystemSmsId(): Long?

    @Query("DELETE FROM provider_tombstones WHERE systemSmsId IN (:ids)")
    protected abstract suspend fun deleteChunk(ids: List<Long>)

    suspend fun deleteByIds(ids: List<Long>) {
        SqliteChunker.chunk(ids).forEach { deleteChunk(it) }
    }

    @Query("SELECT COUNT(*) FROM provider_tombstones")
    abstract suspend fun count(): Int

    /** One bounded page of tombstone ids in id order (the periodic prune walks the table page by page). */
    @Query("SELECT systemSmsId FROM provider_tombstones ORDER BY systemSmsId LIMIT :limit OFFSET :offset")
    abstract suspend fun idsPage(
        limit: Int,
        offset: Int,
    ): List<Long>
}
