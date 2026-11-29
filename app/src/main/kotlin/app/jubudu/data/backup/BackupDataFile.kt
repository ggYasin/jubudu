package app.jubudu.data.backup

import androidx.room.withTransaction
import app.jubudu.data.backup.xml.ExtrasKey
import app.jubudu.data.db.JubuduDatabase
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** A transaction with the content key of the message it came from (row ids differ between phones). */
@Serializable
data class DataFileTransaction(
    val row: TransactionBackup,
    val messageKey: String? = null,
)

/** A reminder with the content key of the message it came from. */
@Serializable
data class DataFileReminder(
    val row: ReminderBackup,
    val messageKey: String? = null,
)

/**
 * The small `jubudu-data-<stamp>.json` written beside the XML backup: what the XML and the extras file
 * do not carry (accounts, transactions, reminders, pinned chats). It holds NO messages. Its [format] marker
 * differs from the old full backup on purpose: the old restore replaces everything, and must never be
 * able to read this file.
 */
@Serializable
data class DataFileDocument(
    val format: String = FORMAT,
    val version: Int = 1,
    val createdAt: Long,
    val accounts: List<AccountBackup> = emptyList(),
    val transactions: List<DataFileTransaction> = emptyList(),
    val reminders: List<DataFileReminder> = emptyList(),
    val pins: List<PinBackup> = emptyList(),
) {
    companion object {
        const val FORMAT = "jubudu-data"
    }
}

/** What a restore of the data file added; [skipped] are rows whose message is not in the app or that were already there. */
data class DataRestoreResult(
    val inFile: Int = 0,
    val accounts: Int = 0,
    val transactions: Int = 0,
    val reminders: Int = 0,
    val pins: Int = 0,
    val skipped: Int = 0,
)

/**
 * Writes and restores the data file. Restore only ADDS: an account, pin, transaction or reminder is inserted
 * when nothing like it exists (accounts and pins by their natural key; a transaction or reminder when its message
 * is in the app and that message has none yet). Rows that exist are never changed. Transactions and reminders
 * that the app derives again from restored messages are therefore not doubled; edits the user made to such rows
 * are not brought back.
 */
@Singleton
class BackupDataFile
    @Inject
    constructor(
        private val database: JubuduDatabase,
        private val json: Json,
    ) {
        @OptIn(ExperimentalSerializationApi::class)
        suspend fun write(
            output: OutputStream,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            val messages = database.messageDao()

            suspend fun keyOf(id: Long): String? = messages.getById(id)?.let { ExtrasKey.forSms(it.timestamp, it.sender, it.body) }
            val doc =
                DataFileDocument(
                    createdAt = nowMs,
                    accounts = database.accountDao().getAll().map { it.toBackup() },
                    transactions = database.transactionDao().getAll().map { DataFileTransaction(it.toBackup(), keyOf(it.rawSmsId)) },
                    reminders = database.reminderDao().getAll().map { DataFileReminder(it.toBackup(), keyOf(it.rawSmsId)) },
                    pins = database.threadPinDao().getAll().map { it.toBackup() },
                )
            json.encodeToStream(DataFileDocument.serializer(), doc, output)
        }

        /** Reads the document; null when [input] is not a data file. */
        @OptIn(ExperimentalSerializationApi::class)
        fun read(input: InputStream): DataFileDocument? =
            try {
                json
                    .decodeFromStream(
                        DataFileDocument.serializer(),
                        input,
                    ).takeIf { it.format == DataFileDocument.FORMAT && it.version <= 1 }
            } catch (e: Exception) {
                null
            }

        fun countOf(doc: DataFileDocument): Int = doc.accounts.size + doc.transactions.size + doc.reminders.size + doc.pins.size

        suspend fun restore(doc: DataFileDocument): DataRestoreResult {
            val issues = RestoreIssues()
            var accounts = 0
            var transactions = 0
            var reminders = 0
            var pins = 0
            var skipped = 0
            val restoreDao = database.restoreDao()
            database.withTransaction {
                for (a in doc.accounts) {
                    if (database.accountDao().find(a.accountNumber, a.bankName) != null) {
                        skipped++
                    } else {
                        database.accountDao().insert(a.toEntity(issues).copy(id = 0))
                        accounts++
                    }
                }
                val have = database.threadPinDao().getAll().mapTo(HashSet()) { it.normalizedSender }
                val newPins = doc.pins.filter { have.add(it.normalizedSender) }
                if (newPins.isNotEmpty()) database.threadPinDao().upsertAll(newPins.map { it.toEntity() })
                pins += newPins.size
                skipped += doc.pins.size - newPins.size

                suspend fun messageIdOf(key: String?): Long? {
                    val ts = key?.split(':')?.getOrNull(1)?.toLongOrNull() ?: return null
                    return restoreDao.messagesAtTimestamp(ts).firstOrNull { ExtrasKey.forSms(it.timestamp, it.sender, it.body) == key }?.id
                }
                for (t in doc.transactions) {
                    val id = messageIdOf(t.messageKey)
                    val entity = t.row.toEntityOrNull(issues)
                    if (id == null || entity == null || database.transactionDao().findByRawSmsId(id) != null) {
                        skipped++
                        continue
                    }
                    val accountId = database.accountDao().find(entity.accountNumber, entity.bankName)?.id
                    database.transactionDao().insert(entity.copy(id = 0, rawSmsId = id, accountId = accountId))
                    transactions++
                }
                for (r in doc.reminders) {
                    val id = messageIdOf(r.messageKey)
                    if (id == null || database.reminderDao().findByRawSmsId(id) != null) {
                        skipped++
                        continue
                    }
                    database.reminderDao().insert(r.row.toEntity(issues).copy(id = 0, rawSmsId = id))
                    reminders++
                }
            }
            return DataRestoreResult(countOf(doc), accounts, transactions, reminders, pins, skipped)
        }
    }
