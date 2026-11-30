package app.jubudu.mms

import android.content.Context
import java.io.File

/**
 * A3: the raw WAP-push notification (m-notification-ind bytes) is spooled to a file BEFORE any database work, because the
 * platform consumes the push and nothing else keeps it. The file is deleted once the notification row is stored and retried
 * at the next app start otherwise. Needs only a [Context].
 */
object PendingPushStore {
    private const val DIR = "mms_pending_push"

    class Pending(
        val file: File,
        val pdu: ByteArray,
        val timestampMs: Long,
        val subscriptionId: Int?,
    )

    /** Saves [pdu]; returns the file, or null when the write failed (the live path still tries the database). */
    fun save(
        context: Context,
        pdu: ByteArray,
        timestampMs: Long,
        subscriptionId: Int?,
    ): File? =
        try {
            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            val name = "$timestampMs-${subscriptionId ?: -1}-${pdu.contentHashCode()}.pdu"
            File(dir, name).also { it.writeBytes(pdu) }
        } catch (e: Exception) {
            null
        }

    /** Process start time (set synchronously in Application.onCreate): only spooled pushes OLDER than it are retried. */
    @Volatile
    var startMs: Long = Long.MAX_VALUE

    fun pending(context: Context): List<Pending> =
        try {
            File(context.filesDir, DIR)
                .listFiles { f -> f.name.endsWith(".pdu") }
                .orEmpty()
                .mapNotNull { f ->
                    val parts = f.name.removeSuffix(".pdu").split('-')
                    val ts = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                    val sub = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 }
                    if (ts >= startMs) return@mapNotNull null
                    Pending(f, f.readBytes(), ts, sub)
                }
        } catch (e: Exception) {
            emptyList()
        }
}
