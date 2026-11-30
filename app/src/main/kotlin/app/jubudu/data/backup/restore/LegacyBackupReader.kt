package app.jubudu.data.backup.restore

import app.jubudu.data.backup.BackupDocument
import app.jubudu.data.backup.DataFileDocument
import app.jubudu.data.backup.DataFileReminder
import app.jubudu.data.backup.DataFileTransaction
import app.jubudu.data.backup.MessageBackup
import app.jubudu.data.backup.xml.ExtrasKey
import app.jubudu.data.backup.xml.MessageExtras
import app.jubudu.data.backup.xml.RestoredBox
import app.jubudu.data.backup.xml.RestoredMessage
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.rules.RuleSources
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.InputStream

/**
 * Reads an OLD full JSON backup (`formatVersion`, `messages`, accounts, transactions, rules, reminders, pins)
 * for an ADD-ONLY restore. It only decodes and maps; it never touches the database. The old "replace everything"
 * restore no longer exists anywhere in the app.
 */
object LegacyBackupReader {
    @OptIn(ExperimentalSerializationApi::class)
    fun read(
        input: InputStream,
        json: Json,
    ): BackupDocument {
        val document =
            try {
                json.decodeFromStream(BackupDocument.serializer(), input)
            } catch (e: Exception) {
                throw RestoreRejectedException("not a valid backup file", e)
            }
        if (document.formatVersion > BackupDocument.FORMAT_VERSION) {
            throw RestoreRejectedException(
                "this backup was written by a newer version of the app (format ${document.formatVersion}): update the app first",
            )
        }
        if (document.formatVersion < 1) throw RestoreRejectedException("not a valid backup file (format ${document.formatVersion})")
        return document
    }

    /** The message of an old backup as the restorer sees a record of the XML: an incoming text message. */
    fun toRestored(m: MessageBackup): RestoredMessage =
        RestoredMessage(
            isMms = false,
            addresses = listOf(m.sender),
            body = m.body,
            date = m.timestamp,
            dateSent = null,
            box = RestoredBox.INBOX,
            read = m.isRead,
            locked = false,
            subscriptionId = null,
            serviceCenter = null,
            protocol = null,
            toa = null,
            scToa = null,
            subject = null,
            status = null,
        )

    /** What the old backup carried per message besides its text, in the form the extras re-attach. */
    fun toExtras(m: MessageBackup): MessageExtras =
        MessageExtras(
            key = ExtrasKey.forSms(m.timestamp, m.sender, m.body),
            category = m.category,
            subCategory = m.subCategory,
            userCategory = m.userCategory,
            userCategoryAt = m.userCategoryAt,
            archived = m.isArchived.takeIf { it },
            // The flag is never restored (it would change the block list at the next start).
            blocked = null,
        )

    /** Accounts, transactions, reminders, pins and the user's rules of the old backup, as a data file document. */
    fun toDataDocument(doc: BackupDocument): DataFileDocument {
        val keyById = doc.messages.associate { it.id to ExtrasKey.forSms(it.timestamp, it.sender, it.body) }
        return DataFileDocument(
            createdAt = doc.createdAt,
            accounts = doc.accounts,
            transactions = doc.transactions.map { DataFileTransaction(it, keyById[it.rawSmsId]) },
            reminders = doc.reminders.map { DataFileReminder(it, keyById[it.rawSmsId]) },
            // A pin of an old file may carry a key of an older keying rule; the sender of one of its messages gives the current key.
            pins =
                doc.pins.map { p ->
                    val m = doc.messages.firstOrNull { it.normalizedSender == p.normalizedSender }
                    if (m != null) p.copy(normalizedSender = SenderNormalizer.normalize(m.sender)) else p
                },
            rules = doc.rules.filter { it.source == RuleSources.USER },
        )
    }
}
