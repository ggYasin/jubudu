package app.jubudu.testing

import app.jubudu.work.BackupDocumentStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * In-memory [BackupDocumentStore] with failure hooks, for the exporter and worker tests.
 * [documents] holds every written document by display name; a fresh buffer per open mirrors
 * the "wt" (truncate) semantics of the real store.
 */
class MemoryBackupDocumentStore : BackupDocumentStore {
    /** False simulates a deleted folder or a revoked permission: nothing can be opened. */
    var available = true
    val documents = LinkedHashMap<String, ByteArrayOutputStream>()

    /** Names for which [rename] fails (as a provider that refuses). */
    val failRenameOf = mutableSetOf<String>()

    /** After this many bytes were written to a document whose name matches [failWriteOf], writing throws. */
    var failWriteAfterBytes: Int? = null
    var failWriteOf: (String) -> Boolean = { false }

    /** Rewrites the bytes handed out by [openForRead] of a name (a corrupt or short read-back). */
    var readTransform: ((name: String, bytes: ByteArray) -> ByteArray)? = null

    val renames = ArrayList<Pair<String, String>>()

    override fun openForWrite(
        fileName: String,
        mimeType: String,
    ): OutputStream? {
        if (!available) return null
        val buffer = ByteArrayOutputStream()
        documents[fileName] = buffer
        val limit = failWriteAfterBytes
        if (limit == null || !failWriteOf(fileName)) return buffer
        return object : OutputStream() {
            override fun write(b: Int) {
                if (buffer.size() + 1 > limit) throw IOException("disk full")
                buffer.write(b)
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                if (buffer.size() + len > limit) throw IOException("disk full")
                buffer.write(b, off, len)
            }
        }
    }

    override fun openForRead(fileName: String): InputStream? {
        if (!available) return null
        val bytes = documents[fileName]?.toByteArray() ?: return null
        return ByteArrayInputStream(readTransform?.invoke(fileName, bytes) ?: bytes)
    }

    override fun rename(
        from: String,
        to: String,
    ): Boolean {
        if (!available || from in failRenameOf || from !in documents || to in documents) return false
        documents[to] = documents.remove(from)!!
        renames += from to to
        return true
    }

    override fun sizeOf(fileName: String): Long = documents[fileName]?.size()?.toLong() ?: -1L

    override fun listFileNames(): List<String> = if (available) documents.keys.toList() else emptyList()

    override fun delete(fileName: String): Boolean = documents.remove(fileName) != null

    fun text(fileName: String): String = documents.getValue(fileName).toString(Charsets.UTF_8.name())
}
