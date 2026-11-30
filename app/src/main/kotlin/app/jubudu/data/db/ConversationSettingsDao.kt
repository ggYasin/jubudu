package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationSettingsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ConversationSettingsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<ConversationSettingsEntity>)

    @Query("DELETE FROM conversation_settings WHERE senderKey = :senderKey")
    suspend fun delete(senderKey: String)

    @Query("SELECT * FROM conversation_settings WHERE senderKey = :senderKey")
    suspend fun get(senderKey: String): ConversationSettingsEntity?

    @Query("SELECT * FROM conversation_settings WHERE senderKey = :senderKey")
    fun observe(senderKey: String): Flow<ConversationSettingsEntity?>

    @Query("SELECT * FROM conversation_settings ORDER BY senderKey")
    suspend fun getAll(): List<ConversationSettingsEntity>
}
