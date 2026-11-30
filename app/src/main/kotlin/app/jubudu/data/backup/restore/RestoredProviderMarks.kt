package app.jubudu.data.backup.restore

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/**
 * The ids of rows a restore wrote into the phone's SMS store. If the process dies after such an insert and before the
 * app commit, the row is an orphan above the importer's high-water mark; the catch-up import would bring it in and
 * notify it as a new message. The catch-up skips the notification for ids listed here.
 *
 * A tiny append-only file of 8-byte ids (a write per insert, no sync needed against a process death). Bounded: only the
 * newest [MAX] ids count and the file is trimmed when it grows past twice that. Cleared when a restore ends normally
 * (done or cancelled): everything it inserted is then committed in the app.
 */
object RestoredProviderMarks {
    const val MAX = 5_000
    private const val FILE_NAME = "restored-provider-ids.bin"

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun record(
        context: Context,
        id: Long,
    ) {
        try {
            val f = file(context)
            RandomAccessFile(f, "rw").use { raf ->
                raf.seek(raf.length())
                raf.writeLong(id)
            }
            if (f.length() > 2L * MAX * 8) {
                val keep = read(context).toList().takeLast(MAX)
                RandomAccessFile(f, "rw").use { raf ->
                    raf.setLength(0)
                    keep.forEach { raf.writeLong(it) }
                }
            }
        } catch (_: Exception) {
            // Best effort: a missing mark can only cause one extra notification after a crash.
        }
    }

    /** The marked ids (newest [MAX]). */
    @Synchronized
    fun read(context: Context): Set<Long> =
        try {
            val f = file(context)
            if (!f.exists()) {
                emptySet()
            } else {
                RandomAccessFile(f, "r").use { raf ->
                    val n = (raf.length() / 8).toInt()
                    val from = (n - MAX).coerceAtLeast(0)
                    raf.seek(from * 8L)
                    val out = LinkedHashSet<Long>()
                    repeat(n - from) { out += raf.readLong() }
                    out
                }
            }
        } catch (_: Exception) {
            emptySet()
        }

    @Synchronized
    fun clear(context: Context) {
        try {
            file(context).delete()
        } catch (_: Exception) {
        }
    }
}
