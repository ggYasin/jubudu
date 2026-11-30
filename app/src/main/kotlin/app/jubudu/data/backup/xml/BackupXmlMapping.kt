package app.jubudu.data.backup.xml

import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.security.MessageDigest
import java.util.TimeZone

/**
 * Pure mapping between app messages and the backup XML model, and from the
 * XML model to [RestoredMessage].
 *
 * Meanings of the documented fields (Android platform values):
 * - `type` / `msg_box`: 1 inbox, 2 sent, 3 draft, 4 outbox, 5 failed, 6 queued.
 *   On restore 4/5/6 become SENT (so nothing is ever sent again); 3 is a draft.
 *   A message still being sent is written as 4; SCHEDULED messages are never
 *   written to the XML (see [isCarriedInXml]), they live in the extras side file.
 * - `status`: -1 none, 0 complete (delivered), 32 pending, 64 failed.
 * - `read`, `locked`: 0/1. `protocol`: SMS TP-PID, 0 when absent. `toa`,
 *   `sc_toa`: type-of-address fields, normally the literal null.
 * - `sub_id`: SIM subscription id (-1 unknown). `date`: ms; `date_sent`: ms on
 *   SMS, SECONDS on MMS. MMS `date` is ms in files of this format but a
 *   10-digit value (seconds, older writers) is accepted.
 */
object BackupXmlMapping {
    const val SELF_ADDRESS_TOKEN = "insert-address-token"
    private const val MMS_MULTIPART = "application/vnd.wap.multipart.related"

    /** Type of address constants of `addr` rows. */
    const val ADDR_FROM = "137"
    const val ADDR_TO = "151"

    /** False for messages that must NOT be in the XML: scheduled (not yet sent) ones. Count them with `skipScheduled`. */
    fun isCarriedInXml(m: MessageEntity): Boolean = m.deliveryStatus != DeliveryStatus.SCHEDULED

    private fun requireCarried(m: MessageEntity) {
        require(isCarriedInXml(m)) { "scheduled messages are not written to the XML; carry them in the extras side file" }
    }

    fun statusFor(
        outgoing: Boolean,
        delivery: DeliveryStatus?,
    ): Int =
        if (!outgoing) {
            -1
        } else {
            when (delivery) {
                DeliveryStatus.DELIVERED -> 0
                DeliveryStatus.SCHEDULED, DeliveryStatus.SENDING -> 32
                DeliveryStatus.FAILED -> 64
                DeliveryStatus.SENT, null -> -1
            }
        }

    /** Type for a message row: failed sends are 5, everything else inbox/sent. */
    fun typeFor(m: MessageEntity): Int =
        when {
            !m.isOutgoing -> 1
            m.deliveryStatus == DeliveryStatus.FAILED -> 5
            m.deliveryStatus == DeliveryStatus.SENDING -> 4
            else -> 2
        }

    /** Optional human-readable date (informational, never read back): `dd/MM/yyyy HH:mm:ss`. */
    fun readableDate(
        millis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String = XmlText.stamp(millis, timeZone.toZoneId())

    fun toXmlSms(
        m: MessageEntity,
        contactName: String? = null,
        readableDate: String? = null,
    ): XmlSms {
        requireCarried(m)
        return XmlSms(
            protocol = "0",
            address = m.sender,
            date = m.timestamp.toString(),
            type = typeFor(m).toString(),
            subject = XML_NULL,
            body = m.body,
            toa = XML_NULL,
            scToa = XML_NULL,
            serviceCenter = XML_NULL,
            read = if (m.isRead || m.isOutgoing) "1" else "0",
            status = statusFor(m.isOutgoing, m.deliveryStatus).toString(),
            locked = "0",
            dateSent = (if (m.isOutgoing) 0L else m.dateSent ?: 0L).toString(),
            subId = (m.subscriptionId ?: -1).toString(),
            readableDate = readableDate,
            contactName = contactName,
        )
    }

    /** An attachment with its metadata and a way to open its bytes (opened once, by the writer). */
    class AttachmentInput(
        val meta: AttachmentEntity,
        val open: () -> InputStream,
    )

    fun toXmlMms(
        m: MessageEntity,
        attachments: List<AttachmentInput>,
        contactName: String? = null,
        readableDate: String? = null,
    ): XmlMms {
        requireCarried(m)
        val box = typeFor(m) // 1 inbox, 2 sent, 4 outbox, 5 failed (same codes as SMS)
        val recipients = parseRecipients(m.mmsRecipients)
        val address = if (m.isOutgoing && recipients.size > 1) recipients.joinToString("~") else m.sender
        val id = mmsDeterministicId(m, attachments, address)
        val attrs = LinkedHashMap<String, String>()
        attrs["date"] = m.timestamp.toString()
        attrs["date_sent"] = ((if (m.isOutgoing) 0L else m.dateSent ?: 0L) / 1000L).toString()
        attrs["msg_box"] = box.toString()
        attrs["read"] = if (m.isRead || m.isOutgoing) "1" else "0"
        attrs["m_type"] = if (m.isOutgoing) "128" else "132"
        attrs["ct_t"] = MMS_MULTIPART
        attrs["text_only"] = if (attachments.isEmpty()) "1" else "0"
        attrs["m_id"] = id
        attrs["tr_id"] = m.mmsTransactionId ?: id
        attrs["locked"] = "0"
        attrs["sub_id"] = (m.subscriptionId ?: -1).toString()
        attrs["address"] = address
        readableDate?.let { attrs["readable_date"] = it }
        contactName?.let { attrs["contact_name"] = it }

        val parts = ArrayList<XmlPart>()
        var seq = 0
        if (m.body.isNotEmpty()) {
            parts += XmlPart(linkedMapOf("seq" to (seq++).toString(), "ct" to "text/plain", "chset" to "106", "text" to m.body))
        }
        for (a in attachments) {
            parts +=
                XmlPart(
                    attributes =
                        linkedMapOf(
                            "seq" to (seq++).toString(),
                            "ct" to a.meta.mimeType,
                            "name" to a.meta.fileName,
                            "cl" to a.meta.fileName,
                            "text" to XML_NULL,
                        ),
                    dataSource = a.open,
                    expectedSize = a.meta.sizeBytes,
                )
        }

        val addrs = ArrayList<XmlAddr>()
        if (m.isOutgoing) {
            addrs += XmlAddr(SELF_ADDRESS_TOKEN, ADDR_FROM)
            if (recipients.isEmpty()) addrs += XmlAddr(m.sender, ADDR_TO) else recipients.forEach { addrs += XmlAddr(it, ADDR_TO) }
        } else {
            addrs += XmlAddr(m.sender, ADDR_FROM)
            recipients.filter { it != m.sender }.forEach { addrs += XmlAddr(it, ADDR_TO) }
        }
        return XmlMms(attrs, parts, addrs)
    }

    /**
     * Deterministic identity for an MMS that has no provider `m_id`: `jubudu-`
     * plus the [mmsContentKey] of what the message is. The same message always
     * gets the same id (a re-export deduplicates), two different messages in
     * one second never share one (the documented duplicate rule, which treats
     * MMS without ids as equal, cannot merge them).
     */
    fun mmsDeterministicId(
        m: MessageEntity,
        attachments: List<AttachmentInput>,
        address: String = m.sender,
    ): String =
        "jubudu-" +
            mmsContentKey(
                m.timestamp,
                if (m.isOutgoing) 2 else 1,
                address,
                m.body,
                attachments.map { it.meta.mimeType to it.meta.sizeBytes },
            )

    /**
     * 16 hex characters of SHA-256 over date (ms), box class (1 incoming, 2 outgoing),
     * addresses (joined with `~`), cleaned text and the (mime type, byte size) of every
     * attachment. Same function on the writing and on the reading side.
     */
    fun mmsContentKey(
        dateMs: Long,
        boxClass: Int,
        addresses: String,
        body: String,
        attachments: List<Pair<String, Long>>,
    ): String {
        val text =
            buildString {
                append(dateMs)
                    .append('\u0001')
                    .append(boxClass)
                    .append('\u0001')
                    .append(addresses.trim())
                    .append('\u0001')
                append(XmlText.sanitize(body)).append('\u0001')
                attachments.forEach { append(it.first.lowercase()).append(':').append(it.second).append(',') }
            }
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return d.take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** The To/Cc recipients stored on an MMS row. */
    fun recipientsOf(m: MessageEntity): List<String> = parseRecipients(m.mmsRecipients)

    /** The recipients of a stored `mmsRecipients` JSON value (empty when none or unreadable). */
    fun recipientsOfJson(json: String?): List<String> = parseRecipients(json)

    private fun parseRecipients(json: String?): List<String> =
        if (json.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { Json.decodeFromString<List<String>>(json) }.getOrDefault(emptyList())
        }

    // ---- XML -> RestoredMessage -------------------------------------------

    private fun nullable(v: String?): String? = if (v == null || v == XML_NULL) null else v

    private fun boxOf(v: String?): RestoredBox =
        when (v?.trim()) {
            "1" -> RestoredBox.INBOX
            "3" -> RestoredBox.DRAFT
            else -> RestoredBox.SENT // 2, and 4/5/6 which must never be re-sent
        }

    private fun splitAddresses(v: String?): List<String> =
        nullable(v)?.split('~')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /** The documented default of a missing `read`: read. Only an explicit 0 is unread. */
    private fun readFlag(v: String?): Boolean = nullable(v)?.trim() != "0"

    /**
     * [literalNullBody]: true for files written by this app (root `jubudu_format`),
     * where a body `null` is real text; in files of the original app it means
     * missing and reads as an empty body (a known limit of that format).
     */
    fun toRestored(
        sms: XmlSms,
        literalNullBody: Boolean = false,
    ): RestoredMessage =
        RestoredMessage(
            isMms = false,
            addresses = splitAddresses(sms.address),
            body = if (literalNullBody) sms.body else nullable(sms.body) ?: "",
            date = sms.date.trim().toLongOrNull() ?: 0L,
            dateSent =
                sms.dateSent
                    .trim()
                    .toLongOrNull()
                    ?.takeIf { it > 0 },
            box = boxOf(sms.type),
            providerType = sms.type.trim().toIntOrNull(),
            read = readFlag(sms.read),
            locked = sms.locked.trim() == "1",
            problems = if (sms.date.trim().toLongOrNull() == null) listOf("missing or invalid date") else emptyList(),
            subscriptionId =
                sms.subId
                    .trim()
                    .toIntOrNull()
                    ?.takeIf { it >= 0 },
            serviceCenter = nullable(sms.serviceCenter),
            protocol = sms.protocol.trim().toIntOrNull(),
            toa = nullable(sms.toa),
            scToa = nullable(sms.scToa),
            subject = nullable(sms.subject),
            status = sms.status.trim().toIntOrNull(),
        )

    /** ms from a value that is ms (13 digits) or seconds (10 digits or fewer). */
    internal fun millisFromMmsDate(v: String?): Long {
        val n = nullable(v)?.trim()?.toLongOrNull() ?: return 0L
        return if (n in 1 until 100_000_000_000L) n * 1000L else n
    }

    fun toRestored(mms: XmlMms): RestoredMessage {
        val addrRows = mms.addrs
        val fromRow = addrRows.firstOrNull { it.type == ADDR_FROM && it.address != SELF_ADDRESS_TOKEN }
        val box = boxOf(mms["msg_box"])
        val explicit = splitAddresses(mms["address"])
        val derived =
            if (box == RestoredBox.INBOX) {
                listOfNotNull(fromRow?.address)
            } else {
                addrRows.filter { it.type == ADDR_TO && it.address != SELF_ADDRESS_TOKEN }.map { it.address }
            }
        val addresses = explicit.ifEmpty { derived.filter { it != XML_NULL } }
        val parts =
            mms.parts.mapIndexed { i, p ->
                RestoredPart(
                    seq = p["seq"]?.trim()?.toIntOrNull() ?: i,
                    contentType = nullable(p["ct"]) ?: "application/octet-stream",
                    fileName = nullable(p["cl"]) ?: nullable(p["name"]),
                    text = nullable(p["text"]),
                    data = p.data,
                    dataLength = p.dataLength,
                )
            }
        val body =
            parts.filter { it.contentType == "text/plain" }.mapNotNull { it.text }.joinToString("\n")
        val rawDate = nullable(mms["date"])?.trim()?.toLongOrNull()
        val dateMs = millisFromMmsDate(mms["date"])
        val recipients =
            addrRows
                .filter {
                    (it.type == ADDR_TO || it.type == "130") && it.address != SELF_ADDRESS_TOKEN &&
                        it.address != XML_NULL
                }.map { it.address }
        val attachmentSizes = parts.filter { it.dataLength >= 0 }.map { (it.contentType) to it.dataLength }
        val sentSeconds = nullable(mms["date_sent"])?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        return RestoredMessage(
            isMms = true,
            addresses = addresses,
            body = body,
            date = dateMs,
            dateSent = sentSeconds?.let { it * 1000L },
            box = box,
            read = readFlag(mms["read"]),
            locked = mms["locked"]?.trim() == "1",
            subscriptionId = nullable(mms["sub_id"])?.trim()?.toIntOrNull()?.takeIf { it >= 0 },
            serviceCenter = null,
            protocol = null,
            toa = null,
            scToa = null,
            subject = nullable(mms["sub"]),
            status = nullable(mms["st"])?.trim()?.toIntOrNull(),
            parts = parts,
            mmsMessageId = nullable(mms["m_id"]),
            mmsTransactionId = nullable(mms["tr_id"]),
            recipients = recipients,
            mmsContentKey =
                mmsContentKey(dateMs, if (box == RestoredBox.INBOX) 1 else 2, addresses.joinToString("~"), body, attachmentSizes),
            problems = if (rawDate == null) listOf("missing or invalid date") else emptyList(),
        )
    }

    /** Maps a record read from a file; pass the file's [header] so own files read a body `null` as text. */
    fun toRestored(
        record: XmlRecord,
        header: XmlBackupHeader? = null,
    ): RestoredMessage =
        when (record) {
            is XmlSms -> toRestored(record, header?.literalNullBodies == true)
            is XmlMms -> toRestored(record)
        }
}
