package app.jubudu.data.backup.restore

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import app.jubudu.data.backup.BackupDataFile
import app.jubudu.data.backup.xml.BackupXmlMapping
import app.jubudu.data.backup.xml.DuplicateDetection
import app.jubudu.data.backup.xml.ExtrasIndex
import app.jubudu.data.backup.xml.ExtrasKey
import app.jubudu.data.backup.xml.InvalidBackupException
import app.jubudu.data.backup.xml.JubuduExtrasReader
import app.jubudu.data.backup.xml.MessageExtras
import app.jubudu.data.backup.xml.MmsDuplicateIndex
import app.jubudu.data.backup.xml.RestoredBox
import app.jubudu.data.backup.xml.RestoredMessage
import app.jubudu.data.backup.xml.SmsBackupXmlReader
import app.jubudu.data.backup.xml.SmsDuplicateIndex
import app.jubudu.data.backup.xml.TruncatedBackupException
import app.jubudu.data.db.DraftEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.repository.ImportedSmsRow
import app.jubudu.data.repository.MessageRepositoryImpl
import app.jubudu.data.repository.MmsAttachmentDraft
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.repository.ThreadIdentity
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.SubCategory
import app.jubudu.mms.AttachmentStore
import app.jubudu.mms.MmsPart
import app.jubudu.sms.DefaultSmsAppHelper
import app.jubudu.sms.TelephonyWriter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Restores messages from an SMS Backup & Restore XML file (written by this app or by the original app),
 * optionally with this app's extras side file.
 *
 * THE RULE: restore only ADDS. It never updates, deletes or replaces a message that exists, in the app's
 * database or in the phone's SMS store. Every write goes to a row this run has just inserted (the extras
 * update is by that row's own id), or is an INSERT ([TelephonyWriter.insertRestoredSms]).
 *
 * How a run goes:
 * 1. The duplicate indexes are filled from the APP's rows (binned ones included). The phone's SMS store is read
 *    too, when it can be: a message that is there but not in the app is added to the app LINKED to the store's
 *    `_id` and is not written to the store again.
 * 2. The file streams once. Per record: no date or address -> a problem; a draft -> skipped; a duplicate
 *    ([SmsDuplicateIndex] / [MmsDuplicateIndex], which also catch repeats inside the file) -> left alone;
 *    the rest is added in batches. A dry run stops here and only counts.
 * 3. SMS go through [MessageRepositoryImpl.persistImportedPage] (the importer's own path: threads, search
 *    text, finance rows, no notification). As the default SMS app a row is first inserted into the phone's
 *    store and keeps that row id, so the catch-up import finds it already there and raises nothing; without
 *    that role (or for a message the bin holds) the row gets a synthetic NEGATIVE provider id: no provider
 *    row has such an id, so it marks "app only" and a later import cannot duplicate it. MMS go through
 *    [MessageRepositoryImpl.insertImportedMms] the same way (their parts become the app's own files).
 * 4. The extras re-attach category, the user's category choice, archive, blocked, bin time, SIM,
 *    failure reason and delivery time, and scheduled messages are recreated (a time already past
 *    becomes a draft instead: a past schedule must never send by itself).
 *
 * A cancelled or failed run keeps what was added; running it again adds the rest (a second run finds
 * the first run's rows as duplicates). Memory is bounded: one batch of messages, attachment bytes go
 * to temporary files, the indexes keep hashes.
 */
@Singleton
class XmlBackupRestorer
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val database: JubuduDatabase,
        private val repository: MessageRepositoryImpl,
        private val telephonyWriter: TelephonyWriter,
        private val attachmentStore: AttachmentStore,
        private val scheduleSink: RestoreScheduleSink,
        private val dataFile: BackupDataFile,
    ) {
        /** The mode a run started now would use. */
        fun currentMode(): RestoreMode =
            if (DefaultSmsAppHelper.isDefaultSmsApp(context)) RestoreMode.PHONE_STORE_AND_APP else RestoreMode.APP_ONLY

        /** Counts what a restore of [source] would do; writes nothing. */
        suspend fun dryRun(
            source: RestoreSource,
            onProgress: suspend (RestoreProgress) -> Unit = {},
        ): RestoreReport = run(source, dryRun = true, nowMs = System.currentTimeMillis(), onProgress = onProgress)

        /** Adds what is missing. Throws [RestoreRejectedException] (nothing changed) for a file that is not a backup. */
        suspend fun restore(
            source: RestoreSource,
            nowMs: Long = System.currentTimeMillis(),
            onProgress: suspend (RestoreProgress) -> Unit = {},
        ): RestoreReport = run(source, dryRun = false, nowMs = nowMs, onProgress = onProgress)

        private class Tally(
            val dryRun: Boolean,
            val mode: RestoreMode,
        ) {
            var inFile = 0
            var alreadyPresent = 0
            var toAdd = 0
            var added = 0
            var smsAdded = 0
            var mmsAdded = 0
            var phone = 0
            var drafts = 0
            var withProblems = 0
            var blocked = 0
            var extras = 0
            var scheduled = 0
            var scheduledDraft = 0
            var scheduledPresent = 0
            var attachmentsLost = 0
            var hadExtras = false
            var dataInFile = 0
            var dataAccounts = 0
            var dataTransactions = 0
            var dataReminders = 0
            var dataPins = 0
            var truncated = false
            var cancelled = false
            val problems = ArrayList<String>()

            fun problem(text: String) {
                if (problems.size <
                    MAX_PROBLEMS
                ) {
                    problems += text
                } else if (problems.size == MAX_PROBLEMS) {
                    problems += "more problems not listed"
                }
            }

            fun snapshot() =
                RestoreReport(
                    dryRun,
                    mode,
                    inFile,
                    alreadyPresent,
                    toAdd,
                    added,
                    smsAdded,
                    mmsAdded,
                    phone,
                    drafts,
                    withProblems,
                    blocked,
                    extras,
                    scheduled,
                    scheduledDraft,
                    scheduledPresent,
                    attachmentsLost,
                    hadExtras,
                    truncated,
                    cancelled,
                    problems.toList(),
                    dataInFile = dataInFile,
                    dataAccounts = dataAccounts,
                    dataTransactions = dataTransactions,
                    dataReminders = dataReminders,
                    dataPins = dataPins,
                )
        }

        private class Pending(
            val message: RestoredMessage,
            val extras: MessageExtras?,
        )

        private suspend fun run(
            source: RestoreSource,
            dryRun: Boolean,
            nowMs: Long,
            onProgress: suspend (RestoreProgress) -> Unit,
        ): RestoreReport =
            withContext(Dispatchers.IO) {
                val mode = currentMode()
                val tally = Tally(dryRun, mode)
                val tempDir = File(context.cacheDir, "restore-${System.nanoTime()}")
                try {
                    val smsIndex = SmsDuplicateIndex()
                    val mmsIndex = MmsDuplicateIndex()
                    loadExisting(smsIndex, mmsIndex)
                    val providerRows = if (dryRun) ProviderRowIndex() else readProviderRows()

                    val extrasIndex = loadExtras(source, tally)
                    val xmlStream = BufferedInputStream(source.openXml(), STREAM_BUFFER)
                    val sunk = ArrayList<File>()
                    val reader =
                        SmsBackupXmlReader(
                            input = xmlStream,
                            dataSink = { _ ->
                                tempDir.mkdirs()
                                val f = File(tempDir, "p${sunk.size}-${System.nanoTime()}")
                                sunk += f
                                f.outputStream().buffered()
                            },
                            onAbortedData = { sunk.lastOrNull()?.delete() },
                        )
                    val header =
                        try {
                            reader.readHeader()
                        } catch (e: IOException) {
                            xmlStream.closeQuietly()
                            throw RestoreRejectedException("not a readable backup file", e)
                        }
                    reader.error?.let {
                        xmlStream.closeQuietly()
                        if (it is InvalidBackupException) throw RestoreRejectedException(it.message ?: "not an SMS backup", it)
                        if (header == null) throw RestoreRejectedException(it.message ?: "not a readable backup file", it)
                    }
                    val total = header?.count ?: -1
                    val batch = ArrayList<Pending>(SMS_BATCH)
                    var nextSmsId = minOf(database.restoreDao().minSystemSmsId() ?: 0L, 0L) - 1L
                    var nextMmsId = minOf(database.restoreDao().minSystemMmsId() ?: 0L, 0L) - 1L
                    val snapshot = if (dryRun) null else repository.rulesSnapshot()
                    var recordNo = 0

                    suspend fun flush() {
                        if (batch.isEmpty()) return
                        nextSmsId = persistSmsBatch(batch, nextSmsId, snapshot!!, mode, nowMs, tally, providerRows)
                        batch.clear()
                    }

                    suspend fun progress() = onProgress(RestoreProgress(recordNo, total, tally.snapshot()))

                    try {
                        for (record in reader.records()) {
                            currentCoroutineContext().ensureActive()
                            recordNo++
                            val m = BackupXmlMapping.toRestored(record, header)
                            tally.inFile++
                            val reason = problemOf(m)
                            if (reason != null) {
                                tally.withProblems++
                                tally.problem("record $recordNo: $reason")
                            } else if (m.box == RestoredBox.DRAFT) {
                                tally.drafts++
                            } else if (if (m.isMms) mmsIndex.checkAndAdd(m) else smsIndex.checkAndAdd(m.date, m.body, m.address)) {
                                tally.alreadyPresent++
                            } else {
                                tally.toAdd++
                                if (!dryRun) {
                                    val e = extrasIndex?.attach(m)
                                    if (m.isMms) {
                                        nextMmsId = addMms(m, e, sunk.toList(), nextMmsId, nowMs, tally)
                                    } else {
                                        batch += Pending(m, e)
                                        if (batch.size >= SMS_BATCH) flush()
                                    }
                                }
                            }
                            // Part files belong to the record just handled; whatever happened, they are done.
                            sunk.forEach { it.delete() }
                            sunk.clear()
                            if (recordNo % PROGRESS_EVERY == 0) {
                                if (!dryRun) flush()
                                progress()
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        tally.cancelled = true
                        withContext(NonCancellable) { progress() }
                        // What is already read is complete work: put it in so a cancel loses nothing it could have kept.
                        if (!dryRun) {
                            withContext(NonCancellable) {
                                runCatching { flush() }
                            }
                        }
                        throw e
                    }
                    if (!dryRun) flush()
                    xmlStream.closeQuietly()
                    val error = reader.error
                    if (error != null) {
                        tally.truncated = error is TruncatedBackupException
                        tally.problem(
                            if (error is TruncatedBackupException) {
                                "the file ends early (cut or damaged): ${reader.recordCount} complete records were read"
                            } else {
                                "reading stopped: ${error.message}"
                            },
                        )
                    } else if (total >= 0 && total != reader.recordCount) {
                        tally.problem("the file says $total records, ${reader.recordCount} were found")
                    }
                    if (extrasIndex != null) restoreScheduled(extrasIndex, nowMs, tally)
                    source.openData?.let { restoreData(it, tally) }
                    progress()
                    val fields =
                        arrayOf(
                            count("inFile", tally.inFile),
                            count("present", tally.alreadyPresent),
                            count("added", tally.added),
                            count("problems", tally.withProblems),
                            flag("appOnly", mode == RestoreMode.APP_ONLY),
                        )
                    if (dryRun) Diag.i(TAG, "restore dry run", *fields) else Diag.i(TAG, "restore finished", *fields)
                    tally.snapshot()
                } finally {
                    tempDir.deleteRecursively()
                }
            }

        private fun problemOf(m: RestoredMessage): String? =
            when {
                m.problems.isNotEmpty() -> m.problems.first()
                m.date <= 0L -> "missing or invalid date"
                m.addresses.isEmpty() -> "no address"
                else -> null
            }

        // region existing messages

        private suspend fun loadExisting(
            sms: SmsDuplicateIndex,
            mms: MmsDuplicateIndex,
        ) {
            val dao = database.restoreDao()
            var after = 0L
            while (true) {
                val page = dao.smsIndexPage(after, INDEX_PAGE)
                if (page.isEmpty()) break
                page.forEach { sms.add(it.timestamp, it.body, it.sender) }
                after = page.last().id
                currentCoroutineContext().ensureActive()
            }
            after = 0L
            while (true) {
                val page = dao.mmsIndexPage(after, INDEX_PAGE)
                if (page.isEmpty()) break
                val attachments = database.attachmentDao().forMessages(page.map { it.id }).groupBy { it.messageId }
                for (r in page) {
                    val recipients = BackupXmlMapping.recipientsOfJson(r.mmsRecipients)
                    val address = if (r.isOutgoing && recipients.size > 1) recipients.joinToString("~") else r.sender
                    val key =
                        BackupXmlMapping.mmsContentKey(
                            r.timestamp,
                            if (r.isOutgoing) 2 else 1,
                            address,
                            r.body,
                            attachments[r.id].orEmpty().map { it.mimeType to it.sizeBytes },
                        )
                    // The app does not know the file's m_id: leave it empty and let the trid and the content key decide.
                    mms.add(r.timestamp / 1000L, null, r.mmsTransactionId, key)
                }
                after = page.last().id
                currentCoroutineContext().ensureActive()
            }
        }

        /** Rows of the phone's own SMS store, when it is readable (no permission or no provider: empty). */
        private fun readProviderRows(): ProviderRowIndex {
            val index = ProviderRowIndex()
            try {
                context.contentResolver
                    .query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.DATE, Telephony.Sms.BODY, Telephony.Sms.ADDRESS),
                        null,
                        null,
                        null,
                    )?.use { c ->
                        val i = c.getColumnIndex(Telephony.Sms._ID)
                        val d = c.getColumnIndex(Telephony.Sms.DATE)
                        val b = c.getColumnIndex(Telephony.Sms.BODY)
                        val a = c.getColumnIndex(Telephony.Sms.ADDRESS)
                        if (i < 0 || d < 0 || b < 0 || a < 0) return index
                        while (c.moveToNext()) index.add(c.getLong(i), c.getLong(d), c.getString(b), c.getString(a))
                    }
            } catch (e: Exception) {
                // No permission to read, or no provider (a test, an emulator without one): nothing is linked.
                Diag.w(TAG, "phone store not readable", e, flag("denied", e is SecurityException))
            }
            return index
        }

        // endregion

        private fun loadExtras(
            source: RestoreSource,
            tally: Tally,
        ): ExtrasIndex? {
            val open = source.openExtras ?: return null
            val stream =
                try {
                    open()
                } catch (e: IOException) {
                    tally.problem("the side file could not be opened: restoring without categories and choices")
                    return null
                }
            return stream.use {
                val reader = JubuduExtrasReader(it)
                val index = ExtrasIndex(reader.entries())
                reader.problems.forEach { p -> tally.problem("side file: $p") }
                tally.hadExtras = true
                index
            }
        }

        // region SMS

        private suspend fun persistSmsBatch(
            batch: List<Pending>,
            firstSyntheticId: Long,
            snapshot: app.jubudu.data.repository.RulesSnapshot,
            mode: RestoreMode,
            nowMs: Long,
            tally: Tally,
            providerRows: ProviderRowIndex,
        ): Long {
            var nextId = firstSyntheticId
            val rows = ArrayList<ImportedSmsRow>(batch.size)
            val byId = HashMap<Long, Pending>(batch.size)
            for (p in batch) {
                val m = p.message
                val outgoing = m.box == RestoredBox.SENT
                val binned = p.extras?.deletedAt != null
                // Already in the phone's store (not yet in the app): link to that row, never write a second copy.
                var systemId: Long? = providerRows.find(m.date, m.body, m.address)
                if (systemId == null && mode == RestoreMode.PHONE_STORE_AND_APP && !binned) {
                    systemId =
                        telephonyWriter.insertRestoredSms(
                            address = m.address,
                            body = m.body,
                            dateMs = m.date,
                            dateSentMs = m.dateSent,
                            outgoing = outgoing,
                            read = m.read,
                            subscriptionId = m.subscriptionId,
                        )
                    if (systemId != null) tally.phone++
                }
                if (systemId == null) systemId = nextId--
                val row =
                    ImportedSmsRow(
                        systemSmsId = systemId,
                        sender = m.address,
                        body = m.body,
                        timestampMs = m.date,
                        isRead = m.read || outgoing,
                        enriched = if (outgoing) null else repository.classify(snapshot, m.address, m.body, m.date),
                        delivered = outgoing && m.status == 0,
                        subscriptionId = m.subscriptionId,
                        dateSentMs = if (outgoing) null else m.dateSent,
                        providerThreadId = null,
                    )
                rows += row
                byId[systemId] = p
            }
            val inserted = repository.persistImportedPage(rows)
            tally.blocked += (batch.size - inserted.size).coerceAtLeast(0)
            tally.smsAdded += inserted.size
            tally.added += inserted.size
            for (entity in inserted) {
                val p = byId[entity.systemSmsId] ?: continue
                applyExtras(entity.id, p.message, p.extras, nowMs, tally)
            }
            return nextId
        }

        // endregion

        // region extras

        private suspend fun applyExtras(
            id: Long,
            m: RestoredMessage,
            e: MessageExtras?,
            nowMs: Long,
            tally: Tally,
        ) {
            val outgoing = m.box == RestoredBox.SENT
            val user = e?.userCategory?.let(::parseCategory)
            val category = user ?: e?.category?.let(::parseCategory)
            val subCategory = e?.subCategory?.let { n -> runCatching { SubCategory.valueOf(n) }.getOrNull() }
            val delivery =
                when {
                    !outgoing -> null
                    e?.deliveredAt != null -> "DELIVERED"
                    m.status == 64 -> "FAILED"
                    else -> null
                }
            val any =
                category != null || e?.archived != null || e?.blocked != null || e?.deletedAt != null ||
                    e?.sendFailureReason != null || e?.deliveredAt != null || delivery != null || e?.mmsContentLocation != null
            if (!any) return
            database.restoreDao().applyExtras(
                id = id,
                category = category?.name,
                subCategory = subCategory?.name,
                userCategory = user?.name,
                userCategoryAt = if (user != null) nowMs else null,
                archived = e?.archived,
                blocked = e?.blocked,
                deletedAt = e?.deletedAt,
                subscriptionId = null,
                sendFailureReason = e?.sendFailureReason,
                deliveredAt = if (outgoing) e?.deliveredAt else null,
                deliveryStatus = delivery,
                mmsContentLocation = e?.mmsContentLocation,
            )
            if (e != null) tally.extras++
        }

        private fun parseCategory(name: String): Category? = runCatching { Category.valueOf(name) }.getOrNull()

        // endregion

        // region MMS

        private suspend fun addMms(
            m: RestoredMessage,
            e: MessageExtras?,
            sunk: List<File>,
            syntheticId: Long,
            nowMs: Long,
            tally: Tally,
        ): Long {
            val outgoing = m.box == RestoredBox.SENT
            // Parts with bytes, in file order; the reader wrote each one's bytes to the next temp file.
            val withBytes = m.parts.filter { it.dataLength >= 0 && !it.contentType.equals("application/smil", true) }
            val allWithData = m.parts.filter { it.dataLength >= 0 }
            val fileOf = HashMap<app.jubudu.data.backup.xml.RestoredPart, File>()
            allWithData.forEachIndexed { i, p -> sunk.getOrNull(i)?.let { fileOf[p] = it } }
            val drafts =
                withBytes.mapIndexed { i, p ->
                    MmsAttachmentDraft(
                        mimeType = p.contentType.lowercase(),
                        fileName = AttachmentStore.fileNameFor(i, MmsPart(p.contentType.lowercase(), p.fileName, ByteArray(0))),
                        sizeBytes = p.dataLength,
                    )
                }
            val entity =
                repository.insertImportedMms(
                    systemMmsId = syntheticId,
                    address = m.address,
                    isOutgoing = outgoing,
                    body = m.body,
                    timestampMs = m.date,
                    dateSentMs = m.dateSent,
                    isRead = m.read || outgoing,
                    providerThreadId = null,
                    subscriptionId = m.subscriptionId,
                    recipients = m.recipients,
                    attachments = drafts,
                )
            if (entity == null) {
                tally.blocked++
                return syntheticId - 1
            }
            tally.mmsAdded++
            tally.added++
            withBytes.forEachIndexed { i, p ->
                val src = fileOf[p]
                val ok =
                    src != null &&
                        try {
                            val dest = attachmentStore.fileFor(entity.id, drafts[i].fileName)
                            dest.parentFile?.mkdirs()
                            src.copyTo(dest, overwrite = true)
                            true
                        } catch (ex: IOException) {
                            false
                        }
                if (!ok) {
                    tally.attachmentsLost++
                    tally.problem("an attachment of the message at ${m.date} could not be stored")
                }
            }
            applyExtras(entity.id, m, e, nowMs, tally)
            return syntheticId - 1
        }

        // endregion

        // region data file

        private suspend fun restoreData(
            open: () -> java.io.InputStream,
            tally: Tally,
        ) {
            val doc =
                try {
                    open().use { dataFile.read(it) }
                } catch (e: IOException) {
                    null
                }
            if (doc == null) {
                tally.problem("the data file (accounts, transactions, reminders, pinned chats) could not be read")
                return
            }
            tally.dataInFile = dataFile.countOf(doc)
            if (tally.dryRun) return
            val r = dataFile.restore(doc)
            tally.dataAccounts = r.accounts
            tally.dataTransactions = r.transactions
            tally.dataReminders = r.reminders
            tally.dataPins = r.pins
        }

        // endregion

        // region scheduled

        private suspend fun restoreScheduled(
            extras: ExtrasIndex,
            nowMs: Long,
            tally: Tally,
        ) {
            if (extras.scheduled.isEmpty()) return
            val existing =
                database
                    .restoreDao()
                    .scheduledIndex()
                    .mapTo(HashSet()) { ExtrasKey.forScheduled(it.sender, it.scheduledAt, it.body) }
            for (entry in extras.scheduled) {
                val s = entry.scheduled ?: continue
                if (!existing.add(ExtrasKey.forScheduled(s.sender, s.scheduledAt, s.body))) {
                    tally.scheduledPresent++
                    continue
                }
                if (tally.dryRun) {
                    if (s.scheduledAt > nowMs) tally.scheduled++ else tally.scheduledDraft++
                    continue
                }
                if (s.scheduledAt > nowMs) {
                    scheduleSink.schedule(s.sender, s.body, s.subscriptionId, s.scheduledAt)
                    tally.scheduled++
                } else {
                    val normalized = SenderNormalizer.normalize(s.sender)
                    val thread = ThreadIdentity.resolve(database.messageDao(), s.sender, normalized, providerThreadId = null)
                    val current = database.draftDao().forThread(thread)
                    when {
                        current == null || current.text.isBlank() -> {
                            database.draftDao().upsert(DraftEntity(thread, s.body, nowMs))
                            tally.scheduledDraft++
                        }

                        current.text == s.body -> {
                            tally.scheduledPresent++
                        }

                        else -> {
                            tally.problem(
                                "a scheduled message to ${s.sender} (time passed) was not restored: the chat has a draft. Its text: ${s.body}",
                            )
                        }
                    }
                }
            }
        }

        // endregion

        companion object {
            private const val TAG = "XmlBackupRestorer"
            private const val SMS_BATCH = 200
            private const val PROGRESS_EVERY = 100
            private const val INDEX_PAGE = 2000
            private const val STREAM_BUFFER = 64 * 1024
            private const val MAX_PROBLEMS = 200
        }
    }

/**
 * The phone's own SMS store, read once: which rows exist and under which `_id`. A message that is in the store
 * but not in the app is NOT written to the store a second time: the app row is linked to the existing `_id`.
 */
internal class ProviderRowIndex {
    private class Row(
        val bodyHash: Long,
        val address: String,
        val id: Long,
    )

    private val byDate = HashMap<Long, MutableList<Row>>()

    fun add(
        id: Long,
        date: Long,
        body: String?,
        address: String?,
    ) {
        byDate.getOrPut(date) { ArrayList(1) } += Row(DuplicateDetection.bodyHash(body), address ?: "", id)
    }

    /** The `_id` of the row that is the same message by the engine's rule, or null. */
    fun find(
        date: Long,
        body: String?,
        address: String?,
    ): Long? {
        val h = DuplicateDetection.bodyHash(body)
        val seconds = DuplicateDetection.truncateToSeconds(date)
        val keys = if (seconds == date) longArrayOf(date) else longArrayOf(date, seconds)
        for (k in keys) {
            for (r in byDate[k] ?: continue) {
                if (r.bodyHash != h || r.address.isEmpty()) continue
                if (DuplicateDetection.addressesMatch(r.address, address ?: "")) return r.id
            }
        }
        return null
    }
}
