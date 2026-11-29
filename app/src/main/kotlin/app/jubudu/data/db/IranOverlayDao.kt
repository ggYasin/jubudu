package app.jubudu.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
abstract class IranOverlayDao {
    @Query("SELECT * FROM rule_overlay ORDER BY family, createdAt, phraseId")
    abstract suspend fun allRows(): List<RuleOverlayEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertRows(rows: List<RuleOverlayEntity>)

    @Query("DELETE FROM rule_overlay WHERE family = :family AND phraseId = :phraseId")
    abstract suspend fun deleteRow(
        family: String,
        phraseId: String,
    )

    @Query("DELETE FROM rule_overlay WHERE family = :family")
    abstract suspend fun deleteRowsOfFamily(family: String)

    @Query("SELECT * FROM family_switch ORDER BY family")
    abstract suspend fun allSwitches(): List<FamilySwitchEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertSwitches(rows: List<FamilySwitchEntity>)

    @Query("DELETE FROM family_switch WHERE family = :family")
    abstract suspend fun deleteSwitch(family: String)
}
