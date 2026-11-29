package app.jubudu.work

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.jubudu.diagnostics.Diag
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seam over SAF tree-document access so [BackupWorker] can be unit-tested
 * without a real documents provider. One store targets one granted backup
 * tree; [openForWrite] returns null when the tree is gone or the persisted
 * permission was revoked - the worker's failure signal.
 */
interface BackupDocumentStore {
    /**
     * Opens the named child document for writing, creating it if absent and
     * truncating any previous content. Returns null when the directory no
     * longer exists or access was revoked.
     */
    fun openForWrite(
        fileName: String,
        mimeType: String = "application/json",
    ): OutputStream?

    /** Opens the named child for reading; null when absent or inaccessible. */
    fun openForRead(fileName: String): InputStream?

    /**
     * Renames [from] to [to] inside the tree. False when [from] is absent, [to] already exists
     * or the provider refused; nothing is overwritten.
     */
    fun rename(
        from: String,
        to: String,
    ): Boolean

    /** Size in bytes of the named child, or -1 when absent or unknown. */
    fun sizeOf(fileName: String): Long

    /** Display names of the tree's children; empty when inaccessible. */
    fun listFileNames(): List<String>

    /** Deletes the named child; false when absent or inaccessible. */
    fun delete(fileName: String): Boolean

    interface Factory {
        fun create(treeUri: Uri): BackupDocumentStore
    }
}

/**
 * Production [BackupDocumentStore] over [DocumentsContract] (framework API -
 * no androidx.documentfile dependency): looks the child up by display name
 * among the tree's children, creates it when missing, and opens it in "wt"
 * (write-truncate) mode so a shorter new backup can never leave trailing
 * bytes of the previous one.
 */
class SafBackupDocumentStore(
    private val context: Context,
    private val treeUri: Uri,
) : BackupDocumentStore {
    override fun listFileNames(): List<String> =
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocumentId)
            buildList {
                context.contentResolver
                    .query(
                        childrenUri,
                        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
            }
        } catch (e: Exception) {
            Diag.w(TAG, "backup directory unavailable for listing", e)
            emptyList()
        }

    override fun delete(fileName: String): Boolean =
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            findChildByName(treeDocumentUri, fileName)
                ?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
                ?: false
        } catch (e: Exception) {
            Diag.w(TAG, "could not delete an old backup", e)
            false
        }

    override fun openForRead(fileName: String): InputStream? =
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            findChildByName(treeDocumentUri, fileName)?.let { context.contentResolver.openInputStream(it) }
        } catch (e: Exception) {
            Diag.w(TAG, "backup document could not be opened for reading", e)
            null
        }

    override fun rename(
        from: String,
        to: String,
    ): Boolean =
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            if (findChildByName(treeDocumentUri, to) != null) {
                false
            } else {
                val source = findChildByName(treeDocumentUri, from)
                // Some providers rename but answer null; the name lookup is the proof.
                source != null &&
                    DocumentsContract.renameDocument(context.contentResolver, source, to) != null &&
                    findChildByName(treeDocumentUri, to) != null
            }
        } catch (e: Exception) {
            Diag.w(TAG, "backup document could not be renamed", e)
            false
        }

    override fun sizeOf(fileName: String): Long =
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            findChildByName(treeDocumentUri, fileName)
                ?.let { uri ->
                    context.contentResolver
                        .query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
                        ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L }
                } ?: -1L
        } catch (e: Exception) {
            -1L
        }

    override fun openForWrite(
        fileName: String,
        mimeType: String,
    ): OutputStream? =
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            val documentUri =
                findChildByName(treeDocumentUri, fileName)
                    ?: DocumentsContract.createDocument(
                        context.contentResolver,
                        treeDocumentUri,
                        mimeType,
                        fileName,
                    )
            documentUri?.let { context.contentResolver.openOutputStream(it, "wt") }
        } catch (e: SecurityException) {
            Diag.w(TAG, "backup directory permission revoked", e)
            null
        } catch (e: Exception) {
            Diag.w(TAG, "backup directory unavailable", e)
            null
        }

    private fun findChildByName(
        treeDocumentUri: Uri,
        fileName: String,
    ): Uri? {
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getDocumentId(treeDocumentUri),
            )
        context.contentResolver
            .query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == fileName) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0))
                    }
                }
            }
        return null
    }

    @Singleton
    class Factory
        @Inject
        constructor(
            @ApplicationContext private val context: Context,
        ) : BackupDocumentStore.Factory {
            override fun create(treeUri: Uri): BackupDocumentStore =
                // A file: location only ever comes from the debug-build trigger (a folder in the app's own files).
                if (treeUri.scheme == "file") {
                    DirectoryBackupDocumentStore(java.io.File(requireNotNull(treeUri.path)))
                } else {
                    SafBackupDocumentStore(context, treeUri)
                }
        }

    private companion object {
        const val TAG = "SafBackupDocumentStore"
    }
}

/**
 * A [BackupDocumentStore] over a plain directory: the app-private files
 * directory for the debug trigger of the emulator test, and tests.
 * Writes go to the final name directly (the exporter does its own
 * temporary-name dance), rename refuses to overwrite.
 */
class DirectoryBackupDocumentStore(
    private val directory: java.io.File,
) : BackupDocumentStore {
    init {
        directory.mkdirs()
    }

    private fun file(name: String) = java.io.File(directory, name)

    override fun openForWrite(
        fileName: String,
        mimeType: String,
    ): OutputStream? =
        try {
            java.io.FileOutputStream(file(fileName))
        } catch (e: java.io.IOException) {
            null
        }

    override fun openForRead(fileName: String): InputStream? =
        file(fileName).takeIf { it.isFile }?.let {
            try {
                java.io.FileInputStream(it)
            } catch (e: java.io.IOException) {
                null
            }
        }

    override fun rename(
        from: String,
        to: String,
    ): Boolean = file(from).isFile && !file(to).exists() && file(from).renameTo(file(to))

    override fun sizeOf(fileName: String): Long = file(fileName).takeIf { it.isFile }?.length() ?: -1L

    override fun listFileNames(): List<String> = directory.list()?.toList().orEmpty()

    override fun delete(fileName: String): Boolean = file(fileName).delete()
}
