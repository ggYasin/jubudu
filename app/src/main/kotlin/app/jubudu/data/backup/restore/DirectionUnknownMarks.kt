package app.jubudu.data.backup.restore

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/**
 * Ids of messages restored from an old JSON backup that has no direction and no matching phone-store row. They are
 * shown as received (they are never written to the phone store), so the conversation labels them "direction unknown".
 * A small append-only file of 8-byte ids with an in-memory copy; the ids are the app-only synthetic ids, which never
 * collide with a phone-store id.
 */
object DirectionUnknownMarks {
    private const val FILE_NAME = "direction-unknown-ids.bin"

    @Volatile private var cache: Set<Long>? = null

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    fun add(
        context: Context,
        id: Long,
    ) {
        try {
            if (id in all(context)) return
            RandomAccessFile(file(context), "rw").use { raf ->
                raf.seek(raf.length())
                raf.writeLong(id)
            }
            cache = all(context) + id
        } catch (_: Exception) {
            // Best effort: a missing mark only loses a small label.
        }
    }

    fun contains(
        context: Context,
        id: Long?,
    ): Boolean = id != null && id in all(context)

    @Synchronized
    private fun all(context: Context): Set<Long> {
        cache?.let { return it }
        val loaded: Set<Long> =
            try {
                val f = file(context)
                if (!f.exists()) {
                    emptySet()
                } else {
                    RandomAccessFile(f, "r").use { raf ->
                        val out = HashSet<Long>()
                        repeat((raf.length() / 8).toInt()) { out += raf.readLong() }
                        out
                    }
                }
            } catch (_: Exception) {
                emptySet()
            }
        cache = loaded
        return loaded
    }

    @Synchronized
    fun clearForTest(context: Context) {
        file(context).delete()
        cache = null
    }
}
