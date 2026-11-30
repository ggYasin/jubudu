package app.jubudu.data.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/** One row of the `conversationSettings` section of the settings backup (rules-port-spec 5.2): the switches of one conversation. */
@Serializable
data class ConversationSettingsRow(
    val senderKey: String,
    val neverSpam: Boolean = false,
    val alwaysSpam: Boolean = false,
    val neverCode: Boolean = false,
    val usesCompany: Boolean = false,
    val strictness: String? = null,
) {
    companion object {
        /** Rows a restore accepts at most (a corrupt or hostile file cannot fill the table). */
        const val MAX_ROWS = 5000

        /** Undecodable and blank-key rows are dropped; the rest are capped at [MAX_ROWS]. Returns the rows and the skipped count. */
        fun parse(
            json: Json,
            element: JsonElement,
        ): Pair<List<ConversationSettingsRow>, Int> {
            val array = element as? JsonArray ?: throw IllegalArgumentException("conversationSettings is not an array")
            var skipped = 0
            val out = ArrayList<ConversationSettingsRow>()
            for (item in array) {
                val row = runCatching { json.decodeFromJsonElement(serializer(), item) }.getOrNull()
                if (row == null || row.senderKey.isBlank() || out.size >= MAX_ROWS) skipped++ else out += row
            }
            return out to skipped
        }
    }
}

/** The slice of the conversation switches the settings backup reads and writes (an interface so tests can fake it). */
interface ConversationSettingsBackupStore {
    suspend fun export(): List<ConversationSettingsRow>

    /** Adds the rows (same sender key replaced) and re-sorts their conversations; returns how many were applied. */
    suspend fun restore(rows: List<ConversationSettingsRow>): Int
}

/** The slice of the Persian pack settings the settings backup reads and writes (an interface so tests can fake it). */
interface IranSettingsBackupStore {
    suspend fun export(): Map<String, String>

    suspend fun restore(values: Map<String, String>)
}
