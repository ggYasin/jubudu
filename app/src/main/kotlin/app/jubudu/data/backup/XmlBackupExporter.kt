package app.jubudu.data.backup

import app.jubudu.data.backup.xml.BackupXmlMapping
import app.jubudu.data.backup.xml.ExtrasBuilder
import app.jubudu.data.backup.xml.JubuduExtrasReader
import app.jubudu.data.backup.xml.JubuduExtrasWriter
import app.jubudu.data.backup.xml.SmsBackupXmlReader
import app.jubudu.data.backup.xml.SmsBackupXmlWriter
import app.jubudu.data.backup.xml.XmlMms
import app.jubudu.data.backup.xml.XmlRecord
import app.jubudu.data.backup.xml.XmlSms
import app.jubudu.data.backup.xml.XmlText
import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.domain.model.BackupKeep
import app.jubudu.domain.model.Category
import app.jubudu.mms.AttachmentStore
import app.jubudu.work.BackupDocumentStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Why a backup failed. Carried to the user as a short, content-free reason. */
enum class BackupFailure {
    /** The folder is gone, the permission was revoked or a file could not be created. */
    FOLDER_UNAVAILABLE,

    /** Reading the messages or writing the files failed (storage full, provider error). */
    WRITE_FAILED,

    /** The writer reported damage (an attachment could not be read, a record could not be written). */
    INCOMPLETE,

    /** The finished file did not read back the same as what was written. */
    VERIFY_FAILED,

    /** The temporary files could not be renamed to their final names. */
    RENAME_FAILED,

    /** The messages changed while the count was taken, three times in a row. */
    CHANGED_DURING_BACKUP,

    /** The system stopped the run (time limit, constraints); the temporary files were removed. */
    INTERRUPTED,

    /**
     * Transitional: the XML backup is saved and verified, but the old-format JSON file next to it
     * (what this app's Restore reads today) could not be written.
     */
    LEGACY_JSON_FAILED,
}

/** A failed backup. [detail] is for the diagnostic log and never contains message content. */
class BackupExportException(
    val failure: BackupFailure,
    val detail: String,
    cause: Throwable? = null,
) : IOException("backup failed: $failure ($detail)", cause)

/** What the user asked for. [nowMs] names the files. */
data class BackupOptions(
    val includeAttachments: Boolean = true,
    val includeBin: Boolean = true,
    val nowMs: Long = System.currentTimeMillis(),
    /** When set, OTP messages older than this are left out (the retention policy of the scheduled backup). */
    val otpCutoffMs: Long? = null,
)

/** A finished, verified backup. */
data class BackupOutcome(
    /** Name of the XML file; the extras file shares its base name. */
    val fileName: String,
    val messages: Int,
    /** Scheduled messages left out of the XML (they are in the extras). */
    val skippedScheduled: Int,
    /** Attachment rows whose file is gone from the phone: the message is in the backup without it. */
    val missingAttachments: Int,
    /** Size of the XML plus the extras file; 0 when the provider does not tell. */
    val sizeBytes: Long,
    val verified: Boolean,
    val finishedAtMs: Long,
)

/**
 * Writes the whole message table as an SMS Backup & Restore XML file plus the
 * `.jubudu-extras.jsonl` side file into a [BackupDocumentStore] folder.
 *
 * Constant memory: messages are read in id pages ([PAGE_SIZE]), attachments
 * are streamed from the app's files, and the count of the root element comes
 * from a count query (SAF streams cannot be rewritten). The row set is pinned
 * at the highest id seen at the start; if rows are deleted or edited while the
 * file is written, the count no longer matches and the pass is repeated.
 *
 * Atomic: everything is written under `.tmp` names, read back and compared
 * (record count, a rolling hash of date, address and body per record,
 * attachment bytes, extras lines), and only then renamed (extras first, XML
 * last: the XML name is what makes a backup exist). Any failure removes the
 * temporary files and leaves the older backups alone. Only one export runs at
 * a time (a lock), so leftover temporary files of a killed run are removed
 * safely at the start of the next one.
 */
@Singleton
class XmlBackupExporter
    @Inject
    constructor(
        private val database: JubuduDatabase,
        private val attachmentStore: AttachmentStore,
    ) {
        private val lock = Mutex()

        /**
         * Runs one backup into [store] and prunes to [keep] afterwards.
         * [onProgress] gets (written so far, total) after each page.
         * @throws BackupExportException when the backup failed; nothing partial is left behind.
         */
        suspend fun export(
            store: BackupDocumentStore,
            options: BackupOptions,
            keep: BackupKeep = BackupKeep.DEFAULT,
            onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> },
        ): BackupOutcome =
            lock.withLock {
                withContext(Dispatchers.IO) {
                    removeLeftovers(store)
                    // Taken inside the lock: a run that waited for another one must not reuse its name.
                    val named = options.copy(nowMs = freeStamp(store, options.nowMs))
                    var outcome: BackupOutcome? = null
                    var attempt = 0
                    val excluded = HashSet<Long>()
                    while (outcome == null) {
                        attempt++
                        try {
                            outcome = runOnce(store, named, excluded, onProgress)
                        } catch (e: UnstableAttachments) {
                            // A file changed or failed while it was read: leave exactly those out and write again.
                            if (attempt >= MAX_ATTEMPTS || !excluded.addAll(e.ids)) {
                                throw BackupExportException(BackupFailure.INCOMPLETE, "attachments kept failing", e)
                            }
                            Diag.i(TAG, "attachments were unstable, repeating without them", count("attachments", e.ids.size))
                        } catch (e: ChangedDuringBackup) {
                            if (attempt >= MAX_ATTEMPTS) {
                                throw BackupExportException(BackupFailure.CHANGED_DURING_BACKUP, "count changed", e)
                            }
                            Diag.i(TAG, "messages changed during the backup, repeating", count("attempt", attempt))
                        }
                    }
                    prune(store, keep, protect = outcome.fileName)
                    outcome
                }
            }

        private class ChangedDuringBackup : IOException("the message count changed while writing")

        /** Attachment files (ids) that changed size or failed while streaming in the pass that just ended. */
        private class UnstableAttachments(
            val ids: Set<Long>,
        ) : IOException("attachment files were unstable while writing")

        /** The first timestamp at or after [nowMs] whose file name is free in [store] (seconds are the name's resolution). */
        private fun freeStamp(
            store: BackupDocumentStore,
            nowMs: Long,
        ): Long {
            val names = store.listFileNames().toSet()
            var t = nowMs
            repeat(MAX_NAME_TRIES) {
                val base = BackupFileNames.xmlBase(t)
                if (BackupFileNames.xmlFile(base) !in names && BackupFileNames.extrasFile(base) !in names) return t
                t += NAME_STEP_MS
            }
            throw BackupExportException(BackupFailure.WRITE_FAILED, "no free file name")
        }

        private suspend fun runOnce(
            store: BackupDocumentStore,
            options: BackupOptions,
            excluded: Set<Long>,
            onProgress: suspend (Int, Int) -> Unit,
        ): BackupOutcome {
            val base = BackupFileNames.xmlBase(options.nowMs)
            val finalXml = BackupFileNames.xmlFile(base)
            val finalExtras = BackupFileNames.extrasFile(base)
            val tmpXml = finalXml + BackupFileNames.TEMP_SUFFIX
            val tmpExtras = finalExtras + BackupFileNames.TEMP_SUFFIX
            var renamedExtras = false
            var success = false
            try {
                val written = writeTemporary(store, options, excluded, base, tmpXml, tmpExtras, onProgress)
                verify(store, tmpXml, tmpExtras, written)
                if (!store.rename(tmpExtras, finalExtras)) {
                    throw BackupExportException(BackupFailure.RENAME_FAILED, "extras")
                }
                renamedExtras = true
                if (!store.rename(tmpXml, finalXml)) {
                    throw BackupExportException(BackupFailure.RENAME_FAILED, "xml")
                }
                success = true
                val size = store.sizeOf(finalXml).coerceAtLeast(0) + store.sizeOf(finalExtras).coerceAtLeast(0)
                return BackupOutcome(
                    fileName = finalXml,
                    messages = written.messages,
                    skippedScheduled = written.skippedScheduled,
                    missingAttachments = written.missingAttachments,
                    sizeBytes = size,
                    verified = true,
                    finishedAtMs = System.currentTimeMillis(),
                )
            } finally {
                if (!success) {
                    // Also on cancellation: no half file may stay behind.
                    withContext(NonCancellable) {
                        store.delete(tmpXml)
                        store.delete(tmpExtras)
                        if (renamedExtras) store.delete(finalExtras)
                    }
                }
            }
        }

        /** What was written, for the read-back comparison. */
        private class Written(
            val messages: Int,
            val skippedScheduled: Int,
            val missingAttachments: Int,
            val digest: RecordDigest,
            val attachmentBytes: Long,
            val extrasEntries: Int,
            val total: Int,
        )

        private suspend fun writeTemporary(
            store: BackupDocumentStore,
            options: BackupOptions,
            excluded: Set<Long>,
            base: String,
            tmpXml: String,
            tmpExtras: String,
            onProgress: suspend (Int, Int) -> Unit,
        ): Written {
            val messageDao = database.messageDao()
            val attachmentDao = database.attachmentDao()
            val highestId = messageDao.highestRowId()
            val total = messageDao.countCarriedByBackup(highestId, options.includeBin, options.otpCutoffMs)
            val xmlOut =
                store.openForWrite(tmpXml, MIME_BINARY)
                    ?: throw BackupExportException(BackupFailure.FOLDER_UNAVAILABLE, "xml document")
            val extrasOut: OutputStream =
                store.openForWrite(tmpExtras, MIME_BINARY) ?: run {
                    quietly { xmlOut.close() }
                    throw BackupExportException(BackupFailure.FOLDER_UNAVAILABLE, "extras document")
                }
            val digest = RecordDigest()
            var attachmentBytes = 0L
            var missing = 0
            // Attachments that failed while read: their id (to leave out next pass) and announced size (for the byte check).
            val unstable = HashSet<Long>()
            val failedBytes = HashMap<Long, Long>()
            var skippedScheduled = 0
            try {
                val xmlWriter = SmsBackupXmlWriter(xmlOut, backupSet = base, backupDate = options.nowMs, count = total)
                val extrasWriter = JubuduExtrasWriter(extrasOut, backupSet = base)
                var after = 0L
                var done = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val page = messageDao.pageAfter(after, PAGE_SIZE)
                    if (page.isEmpty()) break
                    after = page.last().id
                    val rows =
                        page.filter {
                            it.id <= highestId && (options.includeBin || it.deletedAt == null) && !isStaleOtp(it, options.otpCutoffMs)
                        }
                    val attachments = attachmentDao.forMessages(rows.map { it.id }).groupBy { it.messageId }
                    for (m in rows) {
                        val metas = attachments[m.id].orEmpty()
                        val isMms = m.mmsStatus != null || m.attachmentKinds != null || metas.isNotEmpty()
                        if (!BackupXmlMapping.isCarriedInXml(m)) {
                            xmlWriter.skipScheduled()
                            skippedScheduled++
                            ExtrasBuilder.forMessage(m, metas, isMms)?.let { extrasWriter.write(it) }
                            continue
                        }
                        val inputs =
                            if (options.includeAttachments) {
                                metas.mapNotNull { meta ->
                                    val file = attachmentStore.fileFor(m.id, meta.fileName)
                                    if (meta.id !in excluded && file.isFile && canOpen(file)) {
                                        attachmentInput(meta, file) { id, size ->
                                            unstable += id
                                            failedBytes[id] = size
                                        }
                                    } else {
                                        missing++
                                        null
                                    }
                                }
                            } else {
                                emptyList()
                            }
                        if (isMms) {
                            val mms = BackupXmlMapping.toXmlMms(m, inputs)
                            xmlWriter.writeMms(mms)
                            digest.add(mms)
                            attachmentBytes += mms.parts.filter { it.dataSource != null }.sumOf { it.expectedSize }
                        } else {
                            val sms = BackupXmlMapping.toXmlSms(m)
                            xmlWriter.writeSms(sms)
                            digest.add(sms)
                        }
                        ExtrasBuilder.forMessage(m, inputs.map { it.meta }, isMms)?.let { extrasWriter.write(it) }
                        done++
                    }
                    onProgress(done, total)
                    if (after >= highestId) break
                }
                val result = xmlWriter.finish()
                extrasWriter.close()
                if (result.writtenMessages != total) throw ChangedDuringBackup()
                if (!result.isComplete) {
                    // One part that could not be read is written without its bytes and reported; anything else is damage.
                    val attachmentOnly =
                        result.errorCount == result.skippedAttachments + result.truncatedAttachments && unstable.isNotEmpty()
                    if (!attachmentOnly) {
                        throw BackupExportException(BackupFailure.INCOMPLETE, "${result.errorCount} errors: ${result.errors.take(3)}")
                    }
                    if (result.truncatedAttachments > 0) throw UnstableAttachments(unstable)
                    missing += result.skippedAttachments
                    attachmentBytes -= failedBytes.values.sum()
                }
                return Written(
                    messages = result.writtenMessages,
                    skippedScheduled = skippedScheduled,
                    missingAttachments = missing,
                    digest = digest,
                    attachmentBytes = attachmentBytes,
                    extrasEntries = extrasWriter.written,
                    total = total,
                )
            } catch (e: BackupExportException) {
                throw e
            } catch (e: ChangedDuringBackup) {
                throw e
            } catch (e: UnstableAttachments) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                throw BackupExportException(BackupFailure.WRITE_FAILED, e.javaClass.simpleName, e)
            } finally {
                quietly { xmlOut.close() }
                quietly { extrasOut.close() }
            }
        }

        private fun isStaleOtp(
            m: MessageEntity,
            cutoffMs: Long?,
        ): Boolean = cutoffMs != null && m.category == Category.OTP && m.timestamp < cutoffMs

        /** True when the file can be opened for reading now (a part that cannot is counted as missing, not as damage). */
        private fun canOpen(file: File): Boolean =
            try {
                FileInputStream(file).close()
                true
            } catch (_: IOException) {
                false
            }

        private fun attachmentInput(
            meta: AttachmentEntity,
            file: File,
            onFailed: (id: Long, size: Long) -> Unit,
        ): BackupXmlMapping.AttachmentInput {
            // The file is the truth: a row that announces another size would make the writer report damage.
            val size = file.length()
            return BackupXmlMapping.AttachmentInput(meta.copy(sizeBytes = size)) {
                try {
                    WatchedInput(FileInputStream(file), size) { onFailed(meta.id, size) }
                } catch (e: IOException) {
                    onFailed(meta.id, size)
                    throw e
                }
            }
        }

        /** Reports once when the stream fails or ends with another byte count than [expected]. */
        private class WatchedInput(
            source: java.io.InputStream,
            private val expected: Long,
            private val onFailed: () -> Unit,
        ) : java.io.FilterInputStream(source) {
            private var count = 0L
            private var reported = false

            private fun fail() {
                if (!reported) {
                    reported = true
                    onFailed()
                }
            }

            private fun seen(n: Int): Int {
                if (n > 0) {
                    count += n
                } else if (n < 0 && count != expected) {
                    fail()
                }
                return n
            }

            override fun read(): Int =
                try {
                    val b = super.read()
                    if (b >= 0) {
                        count++
                    } else if (count != expected) {
                        fail()
                    }
                    b
                } catch (e: IOException) {
                    fail()
                    throw e
                }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int =
                try {
                    seen(super.read(b, off, len))
                } catch (e: IOException) {
                    fail()
                    throw e
                }
        }

        /** Reads the temporary files back and compares them with [written]; anything different fails the backup. */
        private fun verify(
            store: BackupDocumentStore,
            tmpXml: String,
            tmpExtras: String,
            written: Written,
        ) {
            fun fail(what: String): Nothing = throw BackupExportException(BackupFailure.VERIFY_FAILED, what)
            val readDigest = RecordDigest()
            var records = 0
            var bytes = 0L
            val input = store.openForRead(tmpXml) ?: fail("xml could not be reopened")
            try {
                input.buffered().use { stream ->
                    val reader = SmsBackupXmlReader(stream, dataSink = { _ -> DiscardingStream })
                    val header = reader.readHeader() ?: fail("no root element")
                    for (record in reader.records()) {
                        records++
                        readDigest.add(record)
                        if (record is XmlMms) bytes += record.parts.sumOf { if (it.dataLength > 0) it.dataLength else 0L }
                    }
                    reader.error?.let { fail("read back stopped: ${it.javaClass.simpleName}") }
                    if (header.count != written.total) fail("root count differs")
                }
            } catch (e: BackupExportException) {
                throw e
            } catch (e: Exception) {
                fail("read back failed: ${e.javaClass.simpleName}")
            }
            if (records != written.messages) fail("record count differs")
            if (readDigest.value != written.digest.value) fail("record hash differs")
            if (bytes != written.attachmentBytes) fail("attachment bytes differ")

            val extrasIn = store.openForRead(tmpExtras) ?: fail("extras could not be reopened")
            try {
                extrasIn.buffered().use { stream ->
                    val reader = JubuduExtrasReader(stream)
                    val entries = reader.entries().count()
                    if (reader.problems.isNotEmpty()) fail("extras have unreadable lines")
                    if (entries != written.extrasEntries) fail("extras count differs")
                }
            } catch (e: BackupExportException) {
                throw e
            } catch (e: Exception) {
                fail("extras read back failed: ${e.javaClass.simpleName}")
            }
        }

        /** Removes temporary documents a killed run left in the folder. */
        private fun removeLeftovers(store: BackupDocumentStore) {
            store.listFileNames().filter(BackupFileNames::isXmlTemp).forEach { store.delete(it) }
        }

        /**
         * Keeps the newest [keep] backups (XML + extras = one). Never deletes [protect] (the backup
         * that was just written and verified) and removes extras files that lost their XML.
         * Returns the names that were deleted.
         */
        fun prune(
            store: BackupDocumentStore,
            keep: BackupKeep,
            protect: String? = null,
        ): List<String> {
            val names = store.listFileNames()
            val bases = names.mapNotNull(BackupFileNames::xmlBaseOf).sortedDescending()
            val deleted = ArrayList<String>()
            val limit = keep.count
            if (limit != null) {
                for (base in bases.drop(limit)) {
                    val xml = BackupFileNames.xmlFile(base)
                    if (xml == protect) continue
                    // XML last: if the process dies in between, an orphan extras file is cleaned next time.
                    store.delete(BackupFileNames.extrasFile(base))
                    if (store.delete(xml)) deleted += xml
                }
            }
            val xmlBases = bases.toSet()
            names.mapNotNull(BackupFileNames::extrasBaseOf).filter { it !in xmlBases }.forEach {
                store.delete(BackupFileNames.extrasFile(it))
            }
            return deleted
        }

        private inline fun quietly(block: () -> Unit) {
            try {
                block()
            } catch (_: Exception) {
            }
        }

        private object DiscardingStream : OutputStream() {
            override fun write(b: Int) = Unit

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) = Unit
        }

        private companion object {
            const val TAG = "XmlBackupExporter"
            const val PAGE_SIZE = 200
            const val MAX_ATTEMPTS = 3
            const val MAX_NAME_TRIES = 120
            const val NAME_STEP_MS = 1000L
            const val MIME_BINARY = "application/octet-stream"
        }
    }

/**
 * Order-sensitive 64-bit digest over (date, address, body) of every record. The same
 * function runs over what was written and over what was read back; texts are cleaned
 * first (idempotent), because the file holds the cleaned text.
 */
internal class RecordDigest {
    var value: Long = SEED
        private set

    fun add(sms: XmlSms) = add(sms.date, sms.address, sms.body)

    fun add(mms: XmlMms) =
        add(
            mms["date"] ?: "",
            mms["address"] ?: "",
            mms.parts
                .filter { it["ct"] == "text/plain" }
                .mapNotNull { it["text"] }
                .joinToString("\n"),
        )

    fun add(record: XmlRecord) =
        when (record) {
            is XmlSms -> add(record)
            is XmlMms -> add(record)
        }

    fun add(
        date: String,
        address: String,
        body: String,
    ) {
        var h = value
        h = mix(h, date)
        h = mix(h, XmlText.sanitize(address))
        h = mix(h, XmlText.sanitize(body))
        value = h
    }

    private fun mix(
        start: Long,
        text: String,
    ): Long {
        var h = start
        for (c in text) h = (h xor c.code.toLong()) * PRIME
        return (h xor SEPARATOR) * PRIME
    }

    private companion object {
        const val SEED = -3750763034362895579L
        const val PRIME = 1099511628211L
        const val SEPARATOR = 0x1FL
    }
}
