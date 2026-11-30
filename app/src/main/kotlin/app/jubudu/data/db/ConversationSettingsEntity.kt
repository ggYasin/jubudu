package app.jubudu.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * The per-conversation switches (rules-port-spec 5.2), keyed by the conversation's normalized sender like pins. A row exists only
 * while some switch is set; [strictness] is the future per-conversation level (F25), stored but not shown in the UI.
 */
@Entity(tableName = "conversation_settings")
data class ConversationSettingsEntity(
    @PrimaryKey val senderKey: String,
    @ColumnInfo(defaultValue = "0") val neverSpam: Boolean = false,
    @ColumnInfo(defaultValue = "0") val alwaysSpam: Boolean = false,
    @ColumnInfo(defaultValue = "0") val neverCode: Boolean = false,
    @ColumnInfo(defaultValue = "0") val usesCompany: Boolean = false,
    val strictness: String? = null,
    val updatedAt: Long = 0L,
)
