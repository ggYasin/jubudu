package app.jubudu.data.backup

import app.jubudu.domain.model.Category
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * One manual "Spam" / "Not spam" choice as the settings backup carries it. A message has no
 * id that survives a restore, so the choice is keyed by what identifies the message itself:
 * the sender key (`normalizedSender`), the timestamp and a hash of the body.
 */
data class VerdictRecord(
    val senderKey: String,
    val timestamp: Long,
    val bodyHash: Long,
    val category: Category,
    val markedAt: Long?,
) {
    fun toJson(): JsonObject =
        buildJsonObject {
            put("senderKey", senderKey)
            put("timestamp", timestamp)
            put("bodyHash", bodyHash)
            put("category", category.name)
            markedAt?.let { put("at", it) }
        }

    companion object {
        /** Lenient: an element that is not a complete record yields null and is skipped. */
        fun fromJson(element: JsonElement): VerdictRecord? {
            val o = element as? JsonObject ?: return null
            val sender = (o["senderKey"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val ts = (o["timestamp"] as? JsonPrimitive)?.longOrNull ?: return null
            val hash = (o["bodyHash"] as? JsonPrimitive)?.longOrNull ?: return null
            val category =
                (o["category"] as? JsonPrimitive)?.contentOrNull?.let { n -> Category.entries.firstOrNull { it.name == n } }
                    ?: return null
            return VerdictRecord(sender, ts, hash, category, (o["at"] as? JsonPrimitive)?.longOrNull)
        }

        fun listFromJson(element: JsonElement?): List<VerdictRecord> = (element as? JsonArray).orEmpty().mapNotNull(::fromJson)
    }
}

/** What the settings backup needs from the message store to carry the choices. */
interface VerdictBackupStore {
    /** Every stored choice, keyed for re-attachment. */
    suspend fun records(): List<VerdictRecord>

    /** Re-attaches [records] to the messages they identify (those present now); returns how many matched. */
    suspend fun attach(records: List<VerdictRecord>): Int
}
