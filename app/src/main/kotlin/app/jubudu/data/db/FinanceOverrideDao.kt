package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface FinanceOverrideDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: FinanceOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<FinanceOverrideEntity>)

    @Query("SELECT * FROM finance_overrides WHERE rawSmsId = :rawSmsId")
    suspend fun get(rawSmsId: Long): FinanceOverrideEntity?

    @Query("SELECT * FROM finance_overrides ORDER BY rawSmsId")
    suspend fun getAll(): List<FinanceOverrideEntity>

    @Query("DELETE FROM finance_overrides WHERE rawSmsId = :rawSmsId")
    suspend fun delete(rawSmsId: Long)
}
