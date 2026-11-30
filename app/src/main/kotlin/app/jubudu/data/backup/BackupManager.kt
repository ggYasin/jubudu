package app.jubudu.data.backup

import androidx.room.withTransaction
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.ThreadRekeyer
import app.jubudu.data.rules.RuleSources
import app.jubudu.data.rules.RulesRevision
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.domain.model.Category
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.InputStream
import java.io.OutputStream

/** Outcome of a successful restore, surfaced to the user. */
data class RestoreResult(
    val messages: Int,
    val accounts: Int,
    val transactions: Int,
    val rules: Int,
    val reminders: Int,
    /** Unknown field values replaced with safe defaults (e.g. an unknown category). */
    val defaultedValues: Int,
    /** Rows dropped because no safe default existed (e.g. an unknown transaction type). */
    val skippedRows: Int,
)

/**
 * Local backup and restore of the whole database as a single JSON document.
 *
 * Backups are plain files the user controls; nothing ever leaves the device.
 */
class BackupManager(
    private val database: JubuduDatabase,
    private val json: Json,
    /** Bumped after a restore replaces the user rules; see [RulesRevision]. */
    private val rulesRevision: RulesRevision = RulesRevision(),
) {
    /**
     * Serializes all tables to [output] as JSON. The stream is not closed.
     *
     * Only USER rules are exported: bundled/community rules ship with the APK
     * and re-seeding them from a backup would let a crafted file overwrite
     * them (their ids are public in the repository).
     *
     * @param otpCutoffMs when set, OTP messages older than this timestamp are
     * excluded - automatic backups pass the user's OTP auto-delete cutoff so
     * a backup can never resurrect OTPs the retention policy already deleted.
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun exportTo(
        output: OutputStream,
        otpCutoffMs: Long? = null,
    ) {
        val messages =
            database.messageDao().getAll().filter { message ->
                // Deleted messages never travel: neither rows inside the
                // transient undo window nor recycle-bin residents belong in
                // a backup - restoring one must not resurrect deletions.
                message.deletedAt == null &&
                    (otpCutoffMs == null || message.category != Category.OTP || message.timestamp >= otpCutoffMs)
            }
        val document =
            BackupDocument(
                createdAt = System.currentTimeMillis(),
                messages = messages.map { it.toBackup() },
                accounts = database.accountDao().getAll().map { it.toBackup() },
                transactions = database.transactionDao().getAll().map { it.toBackup() },
                rules = database.ruleDao().getBySource(RuleSources.USER).map { it.toBackup() },
                reminders = database.reminderDao().getAll().map { it.toBackup() },
                pins = database.threadPinDao().getAll().map { it.toBackup() },
            )
        json.encodeToStream(BackupDocument.serializer(), document, output)
        Diag.i(
            TAG,
            "backup exported",
            count("messages", document.messages.size),
            count("transactions", document.transactions.size),
            count("rules", document.rules.size),
            flag("otpCutoff", otpCutoffMs != null),
        )
    }

    private companion object {
        const val TAG = "Backup"
    }
}
