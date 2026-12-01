package app.jubudu.data.backup.restore

import android.content.Context
import android.provider.Telephony
import androidx.room.withTransaction
import app.jubudu.data.backup.BackupDataFile
import app.jubudu.data.backup.BackupDocument
import app.jubudu.data.backup.DataFileDocument
import app.jubudu.data.backup.RestoreRunScope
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
import app.jubudu.data.repository.ProviderTombstones
import app.jubudu.data.repository.SenderNormalizer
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
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Restores messages from an SMS Backup & Restore XML file (written by this app or by the original app), from an
 * old full JSON backup of this app, or the `jubudu-data` file alone, optionally with the extras side file.
 *
 * THE RULE: restore only ADDS. It never updates, deletes or replaces a message that exists, in the app's
 * database or in the phone's SMS store, and it NEVER SENDS anything. Every write goes to a row this run has just
 * inserted, or is an INSERT ([TelephonyWriter.insertRestoredSms]), or gives an app-only row the id of its phone-store
 * twin. The block list is applied BEFORE anything is written or linked, so a blocked message is only left out of
 * the app and no path of the restore can reach the phone store's delete. Scheduled messages come back as drafts
 * and are listed for the user ([RestoredScheduleStore]); nothing is handed to the scheduler.
 *
 * How a run goes:
 * 1. The duplicate indexes are filled from the APP's rows (binned ones included). The phone's SMS and MMS stores are
 *    read too, when they can be: an SMS that is there but not in the app is added to the app LINKED to the store's
 *    `_id` and is not written to the store again; an MMS the store has is left to the importer.
 * 2. The file streams once. Per record: no date or address -> a problem; a draft -> skipped; a duplicate -> left
 *    alone; blocked -> kept out; the rest is added in batches. A dry run stops here and only counts.
 * 3. SMS go through [MessageRepositoryImpl.persistImportedPage] (the importer's path: threads, search text, finance
 *    rows, no notification). As the default SMS app a row is first inserted into the phone's store and keeps that row
 *    id; without that role the row gets a synthetic NEGATIVE id ("app only": a later import links it, never
 *    duplicates it). MMS go through [MessageRepositoryImpl.insertImportedMms] (negative ids, parts become app files).
 * 4. The extras re-attach category, archive, blocked, bin time, failure reason and delivery time; the user's manual
 *    choice goes through the repository's own `setVerdict`.
 *
 * A batch is written under NonCancellable and remembers per row what it already did (the phone-store id it got), so a
 * cancel or a retry can never write a message twice. Running a cancelled or failed restore again adds the rest.
 * Memory is bounded: one batch of messages, attachment bytes go to temporary files, the indexes keep hashes.
 * Only one restore runs at a time, and none while the import or a backup runs ([DataOperationLock]).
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
        private val dataFile: BackupDataFile,
        private val scheduleStore: RestoredScheduleStore,
        private val json: Json,
    ) : RestoreEngine,
        RestoreRunner {
        /** The mode a run started now would use. */
        override fun currentMode(): RestoreMode =
            if (DefaultSmsAppHelper.isDefaultSmsApp(context)) RestoreMode.PHONE_STORE_AND_APP else RestoreMode.APP_ONLY

        /** Counts what a restore of [source] would do; writes nothing. */
        override suspend fun dryRun(
            source: RestoreSource,
            onProgress: suspend (RestoreProgress) -> Unit,
        ): RestoreReport = run(source, dryRun = true, nowMs = System.currentTimeMillis(), onProgress = onProgress)

        /**
         * Adds what is missing. Throws [RestoreRejectedException] (nothing changed) for a file that is not a backup, when
         * a restore, the message import or a backup is already running.
         */
        override suspend fun restore(
            source: RestoreSource,
            nowMs: Long,
            onProgress: suspend (RestoreProgress) -> Unit,
        ): RestoreReport {
            if (!DataOperationLock.tryAcquireRestore()) {
                throw RestoreRejectedException(
                    if (DataOperationLock.restoreRunning()) {
                        "a restore is already running"
                    } else {
                        "the message import or a backup is running: wait for it to finish, then try again"
                    },
                )
            }
            try {
                return run(source, dryRun = false, nowMs = nowMs, onProgress = onProgress)
            } finally {
                DataOperationLock.releaseRestore()
                if (DataOperationLock.takeImportWaiting()) {
                    try {
                        app.jubudu.work.InitialSyncWorker
                            .enqueue(context)
                    } catch (e: Exception) {
                        Diag.w(TAG, "could not start the waiting import", e)
                    }
                }
            }
        }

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
            var broughtBack = 0
            var notInPhoneStore = 0
            var directionUnknown = 0
            var oldFormat = false
            var extras = 0
            var scheduledDraft = 0
            var scheduledPresent = 0
            var attachmentsLost = 0
            var hadExtras = false
            var dataInFile = 0
            var dataAccounts = 0
            var dataTransactions = 0
            var dataReminders = 0
            var dataPins = 0
            var dataRules = 0
            var dataEdited = 0
            var truncated = false
            var cancelled = false
            val problems = ArrayList<String>()

            fun problem(text: String) {
                if (problems.size < MAX_PROBLEMS) {
                    problems += text
                } else if (problems.size == MAX_PROBLEMS) {
                    problems += "more problems not listed"
                }
            }

            fun snapshot() =
                RestoreReport(
                    dryRun = dryRun,
                    mode = mode,
                    inFile = inFile,
                    alreadyPresent = alreadyPresent,
                    toAdd = toAdd,
                    added = added,
                    smsAdded = smsAdded,
                    mmsAdded = mmsAdded,
                    writtenToPhoneStore = phone,
                    skippedDrafts = drafts,
                    withProblems = withProblems,
                    keptOutByBlockList = blocked,
                    broughtBack = broughtBack,
                    notInPhoneStore = notInPhoneStore,
                    directionUnknown = directionUnknown,
                    oldFormat = oldFormat,
                    extrasApplied = extras,
                    scheduledRestored = 0,
                    scheduledAsDraft = scheduledDraft,
                    scheduledAlreadyPresent = scheduledPresent,
                    attachmentsLost = attachmentsLost,
                    hadExtras = hadExtras,
                    truncated = truncated,
                    cancelled = cancelled,
                    problems = problems.toList(),
                    dataInFile = dataInFile,
                    dataAccounts = dataAccounts,
                    dataTransactions = dataTransactions,
                    dataReminders = dataReminders,
                    dataPins = dataPins,
                    dataRules = dataRules,
                    dataEdited = dataEdited,
                )
        }

        /** One message waiting for its batch; remembers what was already done for it, so a retry never repeats it. */
        private class Pending(
            val message: RestoredMessage,
            val extras: MessageExtras?,
        ) {
            /** The id the message has in the phone's store (written or found) or its synthetic app-only id; set once. */
            var systemId: Long? = null
            var syntheticId: Long? = null

            /** Direction from the phone-store row (old JSON only); null = the record's own box decides. */
            var outgoing: Boolean? = null

            /** Old JSON record with no phone-store match: shown as received, but flagged (no classification, no extraction). */
            var directionUnknown = false

            /** A5: the phone's store still has this message live, so a backup "in bin" must not bin the app row. */
            var liveInStore = false

            fun isOutgoing(): Boolean = outgoing ?: (message.box == RestoredBox.SENT)
        }

        /** What a run created: lets the data file copy the user's edits onto exactly these rows, and no others. */
        private class RunLog {
            val messageIds = HashSet<Long>()
            var preexistingAccounts: Set<Long> = emptySet()
        }

        private class VerdictChoice(
            val id: Long,
            val category: Category,
            val markedAt: Long?,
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
                val runLog = RunLog()
                val tempDir = File(context.cacheDir, "restore-${System.nanoTime()}")
                try {
                    val smsIndex = SmsDuplicateIndex()
                    val mmsIndex = MmsDuplicateIndex()
                    loadExisting(smsIndex, mmsIndex)
                    val providerRows = readProviderRows()
                    if (!providerRows.readable && mode == RestoreMode.APP_ONLY) {
                        tally.problem(
                            "the phone's message store could not be read (no permission?): messages that are already there " +
                                "may be added to the app a second time",
                        )
                    }
                    readProviderMms(mmsIndex)
                    val blocked = repository.blockPredicate()

                    val oldDoc: BackupDocument? =
                        source.openOldJson?.let { open ->
                            try {
                                open().use { LegacyBackupReader.read(it, json) }
                            } catch (e: IOException) {
                                throw RestoreRejectedException("not a readable backup file", e)
                            }
                        }
                    val extrasIndex =
                        if (oldDoc != null) {
                            tally.hadExtras = true
                            tally.oldFormat = true
                            ExtrasIndex(oldDoc.messages.asSequence().map(LegacyBackupReader::toExtras))
                        } else {
                            loadExtras(source, tally)
                        }
                    val sunk = ArrayList<File>()
                    var xmlStream: InputStream? = null
                    var reader: SmsBackupXmlReader? = null
                    val records: Sequence<RestoredMessage>
                    var total = -1
                    val openXml = source.openXml
                    when {
                        oldDoc != null -> {
                            total = oldDoc.messages.size
                            records = oldDoc.messages.asSequence().map(LegacyBackupReader::toRestored)
                        }

                        openXml != null -> {
                            val stream = BufferedInputStream(openXml(), STREAM_BUFFER)
                            xmlStream = stream
                            val r =
                                SmsBackupXmlReader(
                                    input = stream,
                                    dataSink = { _ ->
                                        if (dryRun) {
                                            NullOutputStream
                                        } else {
                                            tempDir.mkdirs()
                                            val f = File(tempDir, "p${sunk.size}-${System.nanoTime()}")
                                            sunk += f
                                            f.outputStream().buffered()
                                        }
                                    },
                                    onAbortedData = { sunk.lastOrNull()?.delete() },
                                )
                            reader = r
                            val header =
                                try {
                                    r.readHeader()
                                } catch (e: IOException) {
                                    stream.closeQuietly()
                                    throw RestoreRejectedException("not a readable backup file", e)
                                }
                            r.error?.let {
                                stream.closeQuietly()
                                if (it is InvalidBackupException) throw RestoreRejectedException(it.message ?: "not an SMS backup", it)
                                if (header == null) throw RestoreRejectedException(it.message ?: "not a readable backup file", it)
                            }
                            total = header?.count ?: -1
                            records = r.records().map { BackupXmlMapping.toRestored(it, header) }
                        }

                        else -> {
                            total = 0
                            records = emptySequence()
                        }
                    }
                    if (!dryRun) {
                        runLog.preexistingAccounts =
                            database
                                .accountDao()
                                .getAll()
                                .map { it.id }
                                .toHashSet()
                    }
                    val batch = ArrayList<Pending>(SMS_BATCH)
                    val dao = database.restoreDao()
                    var nextSmsId = minOf(dao.minSystemSmsId() ?: 0L, dao.minTombstoneId() ?: 0L, 0L) - 1L
                    var nextMmsId = minOf(dao.minSystemMmsId() ?: 0L, 0L) - 1L
                    val snapshot = if (dryRun) null else repository.rulesSnapshot()
                    var recordNo = 0

                    suspend fun flush() {
                        if (batch.isEmpty()) return
                        // A batch is short: it is never cut in the middle by a cancel (see Pending for the retry).
                        withContext(NonCancellable) {
                            try {
                                nextSmsId =
                                    persistSmsBatch(
                                        batch,
                                        nextSmsId,
                                        snapshot!!,
                                        mode,
                                        nowMs,
                                        tally,
                                        providerRows,
                                        blocked,
                                        runLog,
                                        oldDoc != null,
                                    )
                            } finally {
                                batch.clear()
                            }
                        }
                    }

                    suspend fun progress() = onProgress(RestoreProgress(recordNo, total, tally.snapshot()))

                    try {
                        for (m in records) {
                            currentCoroutineContext().ensureActive()
                            recordNo++
                            tally.inFile++
                            val reason = problemOf(m)
                            if (reason != null) {
                                tally.withProblems++
                                tally.problem("record $recordNo: $reason")
                            } else if (oldDoc != null && m.date > nowMs) {
                                // The old format has no scheduled state; a time in the future is the one sign of an unsent scheduled message.
                                tally.withProblems++
                                tally.problem(
                                    "record $recordNo: dated in the future (maybe an unsent scheduled message, which the old format cannot tell apart): not restored",
                                )
                            } else if (m.box == RestoredBox.DRAFT) {
                                tally.drafts++
                            } else if (if (m.isMms) mmsIndex.checkAndAdd(m) else smsIndex.checkAndAdd(m.date, m.body, m.address)) {
                                tally.alreadyPresent++
                            } else if (blocked(m.address, m.body)) {
                                // Kept out of the app; nothing is written, linked or deleted anywhere for it.
                                tally.blocked++
                            } else {
                                tally.toAdd++
                                if (!dryRun) {
                                    val e = extrasIndex?.attach(m)
                                    if (m.isMms) {
                                        nextMmsId = addMms(m, e, sunk.toList(), nextMmsId, nowMs, tally, runLog)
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
                                if (runCatching { flush() }.isSuccess) RestoredProviderMarks.clear(context)
                            }
                        }
                        throw e
                    }
                    if (!dryRun) {
                        flush()
                        RestoredProviderMarks.clear(context)
                    }
                    xmlStream?.closeQuietly()
                    val error = reader?.error
                    if (error != null) {
                        tally.truncated = error is TruncatedBackupException
                        tally.problem(
                            if (error is TruncatedBackupException) {
                                "the file ends early (cut or damaged): ${reader?.recordCount} complete records were read"
                            } else {
                                "reading stopped: ${error.message}"
                            },
                        )
                    } else if (reader != null && total >= 0 && total != reader.recordCount) {
                        tally.problem("the file says $total records, ${reader.recordCount} were found")
                    }
                    if (extrasIndex != null) restoreScheduled(extrasIndex, nowMs, tally)
                    when {
                        oldDoc != null -> restoreDataDocument(LegacyBackupReader.toDataDocument(oldDoc), tally, runLog)
                        source.openData != null -> restoreData(source.openData, tally, runLog)
                    }
                    withContext(NonCancellable) { progress() }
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

        /** Rows of the phone's own SMS store, when it is readable (else the index is empty and not [ProviderRowIndex.readable]). */
        private fun readProviderRows(): ProviderRowIndex {
            val index = ProviderRowIndex()
            try {
                context.contentResolver
                    .query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.DATE, Telephony.Sms.BODY, Telephony.Sms.ADDRESS, Telephony.Sms.TYPE),
                        null,
                        null,
                        null,
                    )?.use { c ->
                        val i = c.getColumnIndex(Telephony.Sms._ID)
                        val d = c.getColumnIndex(Telephony.Sms.DATE)
                        val b = c.getColumnIndex(Telephony.Sms.BODY)
                        val a = c.getColumnIndex(Telephony.Sms.ADDRESS)
                        val t = c.getColumnIndex(Telephony.Sms.TYPE)
                        if (i < 0 || d < 0 || b < 0 || a < 0) {
                            index.readable = false
                            return index
                        }
                        while (c.moveToNext()) {
                            index.add(c.getLong(i), c.getLong(d), c.getString(b), c.getString(a), if (t >= 0) c.getInt(t) else 1)
                        }
                    } ?: run { index.readable = false }
            } catch (e: Exception) {
                // No permission to read, or no provider (a test, an emulator without one): nothing is linked.
                index.readable = false
                Diag.w(TAG, "phone store not readable", e, flag("denied", e is SecurityException))
            }
            return index
        }

        /**
         * The phone's MMS store, by `m_id` and `tr_id` (cheap columns): an MMS the store already has is a duplicate here,
         * because the MMS import brings it into the app. Only rows with an id are used, so two id-less rows can never
         * hide a different message.
         */
        private fun readProviderMms(index: MmsDuplicateIndex) {
            try {
                context.contentResolver
                    .query(
                        Telephony.Mms.CONTENT_URI,
                        arrayOf(Telephony.Mms.DATE, Telephony.Mms.MESSAGE_ID, Telephony.Mms.TRANSACTION_ID),
                        null,
                        null,
                        null,
                    )?.use { c ->
                        val d = c.getColumnIndex(Telephony.Mms.DATE)
                        val m = c.getColumnIndex(Telephony.Mms.MESSAGE_ID)
                        val t = c.getColumnIndex(Telephony.Mms.TRANSACTION_ID)
                        if (d < 0 || m < 0 || t < 0) return
                        while (c.moveToNext()) {
                            val mid = c.getString(m)
                            val trid = c.getString(t)
                            if (mid.isNullOrEmpty() && trid.isNullOrEmpty()) continue
                            index.add(c.getLong(d), mid, trid, null)
                        }
                    }
            } catch (e: Exception) {
                Diag.w(TAG, "phone mms store not readable", e, flag("denied", e is SecurityException))
            }
        }

        // endregion

        private fun loadExtras(
            source: RestoreSource,
            tally: Tally,
        ): ExtrasIndex? {
            val open = source.openExtras ?: return null
            return try {
                open().use {
                    val reader = JubuduExtrasReader(it)
                    val index = ExtrasIndex(reader.entries())
                    reader.problems.forEach { p -> tally.problem("side file: $p") }
                    tally.hadExtras = true
                    index
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                tally.problem("the side file could not be read: restoring without categories and choices")
                null
            }
        }

        // region SMS

        /**
         * Writes one batch. Per row it remembers what it already did ([Pending.systemId]), so it is safe to run again
         * for the same rows after a failure: no second phone-store row, no second app row. The tombstone of a message
         * the user deleted for ever earlier is cleared in the same transaction that brings it back (the user asks for
         * it by restoring). Returns the next free synthetic id.
         */
        private suspend fun persistSmsBatch(
            batch: List<Pending>,
            firstSyntheticId: Long,
            snapshot: app.jubudu.data.repository.RulesSnapshot,
            mode: RestoreMode,
            nowMs: Long,
            tally: Tally,
            providerRows: ProviderRowIndex,
            blocked: (String, String) -> Boolean,
            runLog: RunLog,
            legacy: Boolean,
        ): Long {
            var nextId = firstSyntheticId
            val rows = ArrayList<ImportedSmsRow>(batch.size)
            val byId = HashMap<Long, Pending>(batch.size)
            for (p in batch) {
                val m = p.message
                // Defence: the main loop already left blocked messages out; nothing blocked is written or linked.
                if (blocked(m.address, m.body)) {
                    tally.blocked++
                    continue
                }
                val binned = p.extras?.deletedAt != null
                var systemId = p.systemId
                if (systemId == null) {
                    // Already in the phone's store (not yet in the app): link to that row, never write a second copy.
                    val match = providerRows.findRow(m.date, m.body, m.address)
                    systemId = match?.id
                    if (match != null && binned) p.liveInStore = true
                    // The old JSON has no direction: the phone-store row, when there is one, tells.
                    if (legacy) p.outgoing = match?.outgoing ?: false
                    if (legacy && match == null) {
                        tally.directionUnknown++
                        p.directionUnknown = true
                    }
                    // An old JSON is never written into the phone's store (direction, MMS and scheduled state are unknown).
                    if (systemId == null && mode == RestoreMode.PHONE_STORE_AND_APP && !binned && !legacy) {
                        systemId =
                            telephonyWriter.insertRestoredSms(
                                address = m.address,
                                body = m.body,
                                dateMs = m.date,
                                dateSentMs = m.dateSent,
                                outgoing = p.isOutgoing(),
                                failed = m.providerType in UNSENT_TYPES,
                                read = m.read,
                                subscriptionId = m.subscriptionId,
                            )
                        // At once: from here on any retry finds this row and links to it.
                        if (systemId != null) {
                            RestoredProviderMarks.record(context, systemId)
                            val rowType =
                                when {
                                    !p.isOutgoing() -> 1
                                    m.providerType in UNSENT_TYPES -> 5
                                    else -> 2
                                }
                            providerRows.add(systemId, m.date, m.body, m.address, rowType)
                            tally.phone++
                        }
                    }
                    if (systemId == null) {
                        systemId = p.syntheticId ?: nextId--
                        p.syntheticId = systemId
                    }
                    p.systemId = systemId
                    if (p.directionUnknown) DirectionUnknownMarks.add(context, systemId)
                }
                val outgoing = p.isOutgoing()
                val row =
                    ImportedSmsRow(
                        systemSmsId = systemId,
                        sender = m.address,
                        body = m.body,
                        timestampMs = m.date,
                        isRead = m.read || outgoing,
                        enriched = if (outgoing || p.directionUnknown) null else repository.classify(snapshot, m.address, m.body, m.date),
                        delivered = outgoing && m.status == 0,
                        subscriptionId = m.subscriptionId,
                        dateSentMs = if (outgoing) null else m.dateSent,
                        providerThreadId = null,
                        directionUnknown = p.directionUnknown && !outgoing,
                    )
                rows += row
                byId[systemId] = p
            }
            if (rows.isEmpty()) return nextId
            // A message the user deleted for ever (the phone's copy stayed): the explicit restore brings it back.
            val positive = rows.map { it.systemSmsId }.filter { it > 0L }
            val stones = if (positive.isEmpty()) emptyList() else database.providerTombstoneDao().byIds(positive)
            val cleared =
                stones
                    .filter { stone ->
                        val p = byId[stone.systemSmsId]?.message
                        p != null && stone.timestamp == p.date && stone.bodyHash == ProviderTombstones.bodyHash(p.body)
                    }.map { it.systemSmsId }
                    .toHashSet()
            val verdicts = ArrayList<VerdictChoice>()
            val inserted =
                database.withTransaction {
                    if (cleared.isNotEmpty()) database.providerTombstoneDao().deleteByIds(cleared.toList())
                    val ins = repository.persistImportedPage(rows)
                    for (entity in ins) {
                        val p = byId[entity.systemSmsId] ?: continue
                        applyExtras(entity.id, p.message, p.isOutgoing(), p.extras.keepingLive(p.liveInStore), tally, verdicts)
                    }
                    ins
                }
            applyVerdicts(verdicts, nowMs)
            tally.alreadyPresent += (rows.size - inserted.size).coerceAtLeast(0)
            tally.smsAdded += inserted.size
            tally.added += inserted.size
            tally.broughtBack += inserted.count { it.systemSmsId in cleared }
            tally.notInPhoneStore += inserted.count { (it.systemSmsId ?: 0L) < 0L }
            inserted.forEach { runLog.messageIds += it.id }
            return nextId
        }

        // endregion

        // region extras

        /** A5: the store's live copy wins over "in bin" from the backup. */
        private fun MessageExtras?.keepingLive(live: Boolean): MessageExtras? = if (live && this != null) copy(deletedAt = null) else this

        /**
         * Re-attaches what the side file carries to ONE just-inserted row. The manual spam choice is NOT written here:
         * it is collected in [verdicts] and set afterwards through the repository's own [MessageRepositoryImpl.setVerdict].
         */
        private suspend fun applyExtras(
            id: Long,
            m: RestoredMessage,
            outgoing: Boolean,
            e: MessageExtras?,
            tally: Tally,
            verdicts: MutableList<VerdictChoice>,
        ) {
            val user = e?.userCategory?.let(::parseCategory)
            // With a manual choice the choice decides the class (setVerdict classifies); otherwise the saved class is put back.
            val category = if (user == null) e?.category?.let(::parseCategory) else null
            val subCategory = if (user == null) e?.subCategory?.let { n -> runCatching { SubCategory.valueOf(n) }.getOrNull() } else null
            val delivery =
                when {
                    !outgoing -> null
                    e?.deliveredAt != null -> "DELIVERED"
                    m.status == 64 || m.providerType in UNSENT_TYPES -> "FAILED"
                    else -> null
                }
            if (user != null && !outgoing && e.deletedAt == null) verdicts += VerdictChoice(id, user, e.userCategoryAt)
            val any =
                category != null || e?.archived != null || e?.deletedAt != null ||
                    e?.sendFailureReason != null || e?.deliveredAt != null || delivery != null || e?.mmsContentLocation != null
            if (!any) {
                if (user != null) tally.extras++
                return
            }
            database.restoreDao().applyExtras(
                id = id,
                category = category?.name,
                subCategory = subCategory?.name,
                archived = e?.archived,
                // Never restored: a restore must not change the block list (SenderBlocker would fold a flag into it).
                blocked = null,
                deletedAt = e?.deletedAt,
                sendFailureReason = e?.sendFailureReason,
                deliveredAt = if (outgoing) e?.deliveredAt else null,
                deliveryStatus = delivery,
                mmsContentLocation = e?.mmsContentLocation,
            )
            if (e != null) tally.extras++
        }

        /** The manual choices, set through main's [MessageRepositoryImpl.setVerdict] (classification, finance rows and all). */
        private suspend fun applyVerdicts(
            choices: List<VerdictChoice>,
            nowMs: Long,
        ) {
            if (choices.isEmpty()) return
            choices.groupBy({ it.category to (it.markedAt ?: nowMs) }, { it.id }).forEach { (key, ids) ->
                repository.setVerdict(ids, key.first, key.second)
            }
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
            runLog: RunLog,
        ): Long =
            withContext(NonCancellable) {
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
                    return@withContext syntheticId - 1
                }
                tally.mmsAdded++
                tally.added++
                tally.notInPhoneStore++
                runLog.messageIds += entity.id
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
                        tally.problem("an attachment of one MMS could not be stored")
                    }
                }
                val verdicts = ArrayList<VerdictChoice>()
                applyExtras(entity.id, m, outgoing, e, tally, verdicts)
                applyVerdicts(verdicts, nowMs)
                syntheticId - 1
            }

        // endregion

        // region data file

        private suspend fun restoreData(
            open: () -> InputStream,
            tally: Tally,
            runLog: RunLog,
        ) {
            val doc =
                try {
                    open().use { dataFile.read(it) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            if (doc == null) {
                tally.problem("the data file (accounts, transactions, reminders, pinned chats, rules) could not be read")
                return
            }
            restoreDataDocument(doc, tally, runLog)
        }

        private suspend fun restoreDataDocument(
            doc: DataFileDocument,
            tally: Tally,
            runLog: RunLog,
        ) {
            tally.dataInFile = dataFile.countOf(doc)
            if (tally.dryRun) return
            val r = dataFile.restore(doc, RestoreRunScope(runLog.messageIds, runLog.preexistingAccounts))
            tally.dataAccounts = r.accounts
            tally.dataTransactions = r.transactions
            tally.dataReminders = r.reminders
            tally.dataPins = r.pins
            tally.dataRules = r.rules
            tally.dataEdited = r.edited
        }

        // endregion

        // region scheduled

        /**
         * Scheduled messages of the side file come back as DRAFTS, never armed: the copy may already have been sent,
         * changed or cancelled after the backup, or this may be another phone. Each is listed in [RestoredScheduleStore]
         * ("was scheduled for <time>", with "Schedule again" on the restore screen) and put in the chat's draft when
         * that draft is empty. Nothing here can send an SMS.
         */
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
                val key = ExtrasKey.forScheduled(s.sender, s.scheduledAt, s.body)
                if (key in existing || scheduleStore.contains(key)) {
                    tally.scheduledPresent++
                    continue
                }
                existing += key
                tally.scheduledDraft++
                if (tally.dryRun) continue
                scheduleStore.addAll(listOf(RestoredScheduledItem(key, s.sender, s.body, s.scheduledAt, s.subscriptionId)))
                // A draft needs a conversation that exists (a thread id of a sender with no message could later belong to
                // someone else); without one the message is only in the list.
                val normalized = SenderNormalizer.normalize(s.sender)
                val thread = database.messageDao().threadIdFor(normalized) ?: continue
                val current = database.draftDao().forThread(thread)
                if (current == null || current.text.isBlank()) {
                    database.draftDao().upsert(DraftEntity(thread, s.body, nowMs))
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

            /** Provider types outbox, failed, queued: restored as failed, never as sent (and never sent again). */
            private val UNSENT_TYPES = setOf(4, 5, 6)
        }
    }

private object NullOutputStream : OutputStream() {
    override fun write(b: Int) {}

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {}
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
        val type: Int,
    )

    /** A phone-store row found for a record: its `_id` and its provider `type` (1 received, 2 sent, 3 draft, 4 outbox, 5 failed, 6 queued). */
    class Match(
        val id: Long,
        val type: Int,
    ) {
        val outgoing: Boolean get() = type == 2 || type == 4 || type == 5 || type == 6
        val draft: Boolean get() = type == 3
    }

    private val byDate = HashMap<Long, MutableList<Row>>()

    /** False when the store could not be read (no permission, no provider). */
    var readable: Boolean = true

    fun add(
        id: Long,
        date: Long,
        body: String?,
        address: String?,
        type: Int = 1,
    ) {
        byDate.getOrPut(date) { ArrayList(1) } += Row(DuplicateDetection.bodyHash(body), address ?: "", id, type)
    }

    /** The `_id` of the row that is the same message by the engine's rule, or null. */
    fun find(
        date: Long,
        body: String?,
        address: String?,
    ): Long? = findRow(date, body, address)?.id

    fun findRow(
        date: Long,
        body: String?,
        address: String?,
    ): Match? {
        val h = DuplicateDetection.bodyHash(body)
        val seconds = DuplicateDetection.truncateToSeconds(date)
        val keys = if (seconds == date) longArrayOf(date) else longArrayOf(date, seconds)
        for (k in keys) {
            for (r in byDate[k] ?: continue) {
                if (r.bodyHash != h || r.address.isEmpty()) continue
                if (DuplicateDetection.addressesMatch(r.address, address ?: "")) return Match(r.id, r.type)
            }
        }
        return null
    }
}
