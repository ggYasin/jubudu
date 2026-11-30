package app.jubudu.data.backup.restore

import java.io.InputStream

/**
 * What a restore reads: the XML (always) and the extras side file (when there is one next to it or the
 * user picked it). Both are opened by function so the dry run and the real run can each read from the start.
 */
class RestoreSource(
    val label: String,
    /** The XML backup; null for a restore of the data file alone or of an old JSON backup. */
    val openXml: (() -> InputStream)?,
    val openExtras: (() -> InputStream)? = null,
    /** The `jubudu-data` file (accounts, transactions, reminders, pins, rules) of the same backup, when there is one. */
    val openData: (() -> InputStream)? = null,
    /** An OLD full JSON backup: its messages go through the same add-only path, its other tables are added where missing. */
    val openOldJson: (() -> InputStream)? = null,
)

/** Where restored messages go. */
enum class RestoreMode {
    /** This app is the default SMS app: SMS go into the phone's store AND the app's database. */
    PHONE_STORE_AND_APP,

    /** Not the default app: the phone's store cannot be written; messages go to the app's database only. */
    APP_ONLY,
}

/**
 * Counts of a restore, as a dry run predicts them or as a run produced them. [problems] are short lines
 * for the user (they may name a record number or a number and a date; they are copied from the result screen).
 */
data class RestoreReport(
    val dryRun: Boolean,
    val mode: RestoreMode,
    /** Records read from the file (messages, not counting the scheduled ones of the side file). */
    val inFile: Int = 0,
    /** Records that are already in the app (or twice in the file): left alone. */
    val alreadyPresent: Int = 0,
    /** Records that are new: what a dry run says would be added. */
    val toAdd: Int = 0,
    /** Records actually added by a real run. */
    val added: Int = 0,
    val smsAdded: Int = 0,
    val mmsAdded: Int = 0,
    /** Of [smsAdded], written to the phone's store too. */
    val writtenToPhoneStore: Int = 0,
    /** Drafts in the file: not restored (a draft is not a message). */
    val skippedDrafts: Int = 0,
    /** Records with a problem (no date, no address): not restored. */
    val withProblems: Int = 0,
    /** Records the current block list kept out of the app (nothing was written, linked or deleted for them). */
    val keptOutByBlockList: Int = 0,
    /** Messages the user had deleted for ever (the phone's copy stayed) that this restore brought back. */
    val broughtBack: Int = 0,
    /** Of the messages added, those that exist ONLY in the app (not in the phone's store): all MMS, SMS without the default-app role. */
    val notInPhoneStore: Int = 0,
    /** Old JSON records not found in the phone's store: kept in the app only, as received messages; the old format has no direction. */
    val directionUnknown: Int = 0,
    /** The file is an old JSON backup, which does not record which messages were sent. */
    val oldFormat: Boolean = false,
    /** Rows that got what the side file carries (category, choice, archive, bin, SIM, failure, delivery). */
    val extrasApplied: Int = 0,
    val scheduledRestored: Int = 0,
    val scheduledAsDraft: Int = 0,
    val scheduledAlreadyPresent: Int = 0,
    /** Attachments of restored MMS whose file could not be stored. */
    val attachmentsLost: Int = 0,
    val hadExtras: Boolean = false,
    /** The file ended early (cut). Everything complete before the cut is counted. */
    val truncated: Boolean = false,
    val cancelled: Boolean = false,
    val problems: List<String> = emptyList(),
    /** Items in the data file (accounts, transactions, reminders, pinned chats). */
    val dataInFile: Int = 0,
    val dataAccounts: Int = 0,
    val dataTransactions: Int = 0,
    val dataReminders: Int = 0,
    val dataPins: Int = 0,
    val dataRules: Int = 0,
    /** Rows this restore derived that got the user's notes, dismissals and hand edits from the data file. */
    val dataEdited: Int = 0,
)

/** Progress callback payload: [report] is a snapshot of the counts so far; [total] is the file's own count or -1. */
class RestoreProgress(
    val done: Int,
    val total: Int,
    val report: RestoreReport,
)

/** Thrown when the file is not a backup this restore can read at all (nothing was changed). */
class RestoreRejectedException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Hands a message to the app's scheduler. Only the screen's explicit "Schedule again" action uses it; the restorer
 * itself has no access to it, so a restore cannot arm a send.
 */
fun interface RestoreScheduleSink {
    suspend fun schedule(
        destination: String,
        body: String,
        subscriptionId: Int?,
        scheduledAtMs: Long,
    ): Long
}

/**
 * After a successful "Schedule again": removes the draft the restore put into the chat, but only while it still holds
 * exactly the restored text. Returns true when it was removed or there was none, false when the user changed it
 * (the draft is then left and the user is told).
 */
fun interface RestoredDraftCleaner {
    suspend fun removeIfUnchanged(
        recipient: String,
        body: String,
    ): Boolean
}

internal fun InputStream.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
    }
}
