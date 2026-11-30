package app.jubudu.data.backup

import androidx.room.withTransaction
import app.jubudu.data.backup.xml.ExtrasKey
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.repository.IrFinancePersistence
import app.jubudu.data.rules.RuleSources
import app.jubudu.data.rules.RulesRevision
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

/** A finance correction with the content key of the message it belongs to. */
@Serializable
data class DataFileOverride(
    val row: FinanceOverrideBackup,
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
    /** The user's own rules (bundled and community rules ship with the app and never travel). */
    val rules: List<RuleBackup> = emptyList(),
    /** The user's finance corrections (finance-port-spec 4.4); absent in older files. */
    val financeOverrides: List<DataFileOverride> = emptyList(),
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
    val rules: Int = 0,
    val skipped: Int = 0,
    /** Rows this restore had itself just derived, that got the user's notes, dismissals and hand edits from the file. */
    val edited: Int = 0,
)

/**
 * What a restore run itself created, so the data file may copy the user's edits (a transaction note, a dismissed
 * reminder, a hand-edited account) onto THOSE rows. Rows that existed before the run are never touched.
 */
class RestoreRunScope(
    /** App ids of the messages this run inserted. */
    val messageIds: Set<Long>,
    /** Account ids that existed before the run began. */
    val preexistingAccountIds: Set<Long>,
)

/**
 * Writes and restores the data file. Restore only ADDS: an account, pin, rule, transaction or reminder is inserted
 * when nothing like it exists (accounts and pins by their natural key, rules by id; a transaction or reminder when
 * its message is in the app and that message has none yet). Rows that existed before the restore are never changed.
 * Transactions and reminders that the app derives again from restored messages are not doubled; the user's edits
 * (note, dismissal, hand-edited account) are copied onto the rows THIS RUN derived ([RestoreRunScope]) and onto no other.
 */
@Singleton
class BackupDataFile
    @Inject
    constructor(
        private val database: JubuduDatabase,
        private val json: Json,
        private val rulesRevision: RulesRevision = RulesRevision(),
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
                    rules = database.ruleDao().getBySource(RuleSources.USER).map { it.toBackup() },
                    financeOverrides =
                        database.financeOverrideDao().getAll().mapNotNull { o ->
                            keyOf(o.rawSmsId)?.let { DataFileOverride(o.toBackup(), it) }
                        },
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

        fun countOf(doc: DataFileDocument): Int =
            doc.accounts.size + doc.transactions.size + doc.reminders.size + doc.pins.size + doc.rules.size + doc.financeOverrides.size

        suspend fun restore(
            doc: DataFileDocument,
            thisRun: RestoreRunScope? = null,
        ): DataRestoreResult {
            val issues = RestoreIssues()
            var accounts = 0
            var transactions = 0
            var reminders = 0
            var pins = 0
            var rules = 0
            var skipped = 0
            var edited = 0
            val restoreDao = database.restoreDao()
            database.withTransaction {
                for (a in doc.accounts) {
                    val found = database.accountDao().find(a.accountNumber, a.bankName)
                    if (found == null) {
                        database.accountDao().insert(a.toEntity(issues).copy(id = 0))
                        accounts++
                    } else {
                        skipped++
                        // An account this run's own messages just created: the user's hand edits come back onto it.
                        if (thisRun != null && found.id !in thisRun.preexistingAccountIds) {
                            val mine = a.toEntity(issues)
                            database.accountDao().update(
                                found.copy(
                                    type = mine.type,
                                    nickname = mine.nickname ?: found.nickname,
                                    creditLimit = mine.creditLimit ?: found.creditLimit,
                                ),
                            )
                            edited++
                        }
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
                    if (id == null || entity == null) {
                        skipped++
                        continue
                    }
                    val derived = database.transactionDao().findByRawSmsId(id)
                    if (derived != null) {
                        skipped++
                        if (thisRun != null && id in thisRun.messageIds && entity.note != null && derived.note != entity.note) {
                            database.transactionDao().update(derived.copy(note = entity.note))
                            edited++
                        }
                        continue
                    }
                    val accountId = database.accountDao().find(entity.accountNumber, entity.bankName)?.id
                    database.transactionDao().insert(entity.copy(id = 0, rawSmsId = id, accountId = accountId))
                    transactions++
                }
                for (r in doc.reminders) {
                    val id = messageIdOf(r.messageKey)
                    if (id == null) {
                        skipped++
                        continue
                    }
                    val derived = database.reminderDao().findByRawSmsId(id)
                    if (derived != null) {
                        skipped++
                        val at = r.row.dismissedAt
                        if (thisRun != null && id in thisRun.messageIds && at != null && derived.dismissedAt == null) {
                            database.reminderDao().setDismissed(listOf(derived.id), at)
                            edited++
                        }
                        continue
                    }
                    database.reminderDao().insert(r.row.toEntity(issues).copy(id = 0, rawSmsId = id))
                    reminders++
                }
                // Finance corrections: added where the message has none; on rows this run derived they are applied now.
                val persistence = IrFinancePersistence(database, json)
                for (o in doc.financeOverrides) {
                    val id = messageIdOf(o.messageKey)
                    if (id == null || database.financeOverrideDao().get(id) != null) {
                        skipped++
                        continue
                    }
                    database.financeOverrideDao().upsert(o.row.toEntity(id))
                    if (thisRun != null && id in thisRun.messageIds) {
                        database.transactionDao().findByRawSmsId(id)?.let {
                            persistence.applyOverrides(it.id)
                            edited++
                        }
                    }
                }
                // The user's rules: added where no rule has the id yet, never replaced.
                for (rule in doc.rules) {
                    val entity = rule.toUserEntity()
                    if (database.ruleDao().getById(entity.id) == null) {
                        database.ruleDao().insert(entity)
                        rules++
                    } else {
                        skipped++
                    }
                }
            }
            if (rules > 0) rulesRevision.bump()
            return DataRestoreResult(countOf(doc), accounts, transactions, reminders, pins, rules, skipped, edited)
        }
    }
