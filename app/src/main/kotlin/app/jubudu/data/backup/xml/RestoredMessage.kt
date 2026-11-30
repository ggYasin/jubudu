package app.jubudu.data.backup.xml

/** Direction/box of a restored message, reduced to what a restore needs. */
enum class RestoredBox { INBOX, SENT, DRAFT }

/** One MMS part in neutral form. [data] is null for text parts and for parts whose bytes went to a sink. */
class RestoredPart(
    val seq: Int,
    val contentType: String,
    val fileName: String?,
    val text: String?,
    val data: ByteArray?,
    val dataLength: Long,
)

/**
 * A message read from a backup, independent of the XML and of any store.
 * Times are epoch milliseconds. A literal `null` in the file is null here
 * (an SMS body "null" therefore reads back as null: a known limit of the format).
 */
class RestoredMessage(
    val isMms: Boolean,
    /** Peer address; a group is the addresses joined with `~` in the file, split here. */
    val addresses: List<String>,
    val body: String,
    val date: Long,
    val dateSent: Long?,
    val box: RestoredBox,
    val read: Boolean,
    val locked: Boolean,
    val subscriptionId: Int?,
    val serviceCenter: String?,
    val protocol: Int?,
    val toa: String?,
    val scToa: String?,
    val subject: String?,
    /** Raw `status` value (-1 none, 0 complete, 32 pending, 64 failed), null when unknown. */
    val status: Int?,
    val parts: List<RestoredPart> = emptyList(),
    /** MMS only: the `m_id` and `tr_id` columns, used by MMS duplicate detection. */
    val mmsMessageId: String? = null,
    val mmsTransactionId: String? = null,
    /** MMS only: To/Cc addresses of the `addrs` rows (without the own-address token). */
    val recipients: List<String> = emptyList(),
    /** MMS only: [BackupXmlMapping.mmsContentKey] of the message (date, box class, addresses, text, attachment sizes). */
    val mmsContentKey: String? = null,
    /** Reasons the record should not be restored as is (for example a missing date); empty when fine. */
    val problems: List<String> = emptyList(),
    /** SMS only: the raw provider `type` of the record (4 outbox, 5 failed, 6 queued are restored as failed, never sent). */
    val providerType: Int? = null,
) {
    /** First address, or "" when none. */
    val address: String get() = addresses.firstOrNull() ?: ""
}
