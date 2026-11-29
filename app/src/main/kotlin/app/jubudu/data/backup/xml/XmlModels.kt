package app.jubudu.data.backup.xml

import java.io.InputStream

/** Literal text the SMS Backup & Restore format writes for a missing value. */
const val XML_NULL = "null"

/** Root element attributes of a backup file (`smses`). Missing attributes are null. */
data class XmlBackupHeader(
    val count: Int?,
    val backupSet: String?,
    val backupDate: Long?,
    val type: String?,
    /**
     * `jubudu_format` marker of files written by this app (null in files of the
     * original app). With a marker, a literal `null` body is real text, see
     * [BackupXmlMapping.toRestored].
     */
    val jubuduFormat: Int? = null,
) {
    /** True when the writer was this app: a body `null` is text, not a missing value. */
    val literalNullBodies: Boolean get() = jubuduFormat != null
}

/** One record of a backup file: an [XmlSms] or an [XmlMms]. */
sealed interface XmlRecord

/**
 * An `sms` element: the 14 documented attributes in file order. Every value
 * is the raw attribute text, so a missing value is the literal [XML_NULL]
 * (the format cannot tell it from a real text "null"). [readableDate] and
 * [contactName] are optional extras that are written for humans and never
 * read back.
 */
data class XmlSms(
    val protocol: String = "0",
    val address: String = XML_NULL,
    val date: String = XML_NULL,
    val type: String = "1",
    val subject: String = XML_NULL,
    val body: String = XML_NULL,
    val toa: String = XML_NULL,
    val scToa: String = XML_NULL,
    val serviceCenter: String = XML_NULL,
    val read: String = "1",
    val status: String = "-1",
    val locked: String = "0",
    val dateSent: String = "0",
    val subId: String = "-1",
    val readableDate: String? = null,
    val contactName: String? = null,
    /** Unknown attributes found by the reader (for example `s_chat`), kept and written back after the known ones. */
    val extraAttributes: Map<String, String> = emptyMap(),
) : XmlRecord {
    /** Attribute name/value pairs in the documented order. */
    fun attributes(): List<Pair<String, String>> =
        buildList {
            add("protocol" to protocol)
            add("address" to address)
            add("date" to date)
            add("type" to type)
            add("subject" to subject)
            add("body" to body)
            add("toa" to toa)
            add("sc_toa" to scToa)
            add("service_center" to serviceCenter)
            add("read" to read)
            add("status" to status)
            add("locked" to locked)
            add("date_sent" to dateSent)
            add("sub_id" to subId)
            readableDate?.let { add("readable_date" to it) }
            contactName?.let { add("contact_name" to it) }
            extraAttributes.forEach { (k, v) -> add(k to v) }
        }

    companion object {
        /** Names of the 14 documented attributes. */
        val CORE_ATTRIBUTES: Set<String> =
            setOf(
                "protocol",
                "address",
                "date",
                "type",
                "subject",
                "body",
                "toa",
                "sc_toa",
                "service_center",
                "read",
                "status",
                "locked",
                "date_sent",
                "sub_id",
            )

        /** Builds an [XmlSms] from parsed attributes; absent attributes become the literal null. */
        fun fromAttributes(a: Map<String, String>): XmlSms =
            XmlSms(
                protocol = a["protocol"] ?: XML_NULL,
                address = a["address"] ?: XML_NULL,
                date = a["date"] ?: XML_NULL,
                type = a["type"] ?: XML_NULL,
                subject = a["subject"] ?: XML_NULL,
                body = a["body"] ?: XML_NULL,
                toa = a["toa"] ?: XML_NULL,
                scToa = a["sc_toa"] ?: XML_NULL,
                serviceCenter = a["service_center"] ?: XML_NULL,
                read = a["read"] ?: XML_NULL,
                status = a["status"] ?: XML_NULL,
                locked = a["locked"] ?: XML_NULL,
                dateSent = a["date_sent"] ?: XML_NULL,
                subId = a["sub_id"] ?: XML_NULL,
                readableDate = a["readable_date"],
                contactName = a["contact_name"],
                extraAttributes = a.filterKeys { it !in CORE_ATTRIBUTES && it != "readable_date" && it != "contact_name" },
            )
    }
}

/**
 * An `mms` element. [attributes] holds every device column as written (the
 * set and order differ per device, so nothing is assumed), including
 * `address`, `readable_date` and `contact_name` when present.
 */
data class XmlMms(
    val attributes: Map<String, String>,
    val parts: List<XmlPart> = emptyList(),
    val addrs: List<XmlAddr> = emptyList(),
) : XmlRecord {
    operator fun get(name: String): String? = attributes[name]
}

/**
 * A `part` element. Binary content is given as [data] (reader and writer) or,
 * for the writer, as [dataSource] which is opened once and streamed into
 * base64 without loading the file. The reader fills [data], or, when it was
 * given a data sink, leaves [data] null and sets [dataLength] to the number
 * of decoded bytes it wrote to the sink. [hasData] is true when a `data`
 * attribute was present (an empty file gives `data=""`).
 */
class XmlPart(
    val attributes: Map<String, String>,
    val data: ByteArray? = null,
    val dataSource: (() -> InputStream)? = null,
    val dataLength: Long = data?.size?.toLong() ?: -1L,
    val hasData: Boolean = data != null || dataSource != null || dataLength >= 0,
    /** Writer only: the size the source is expected to have (-1 unknown); a different streamed size is reported as an error. */
    val expectedSize: Long = -1L,
) {
    operator fun get(name: String): String? = attributes[name]

    override fun toString(): String = "XmlPart($attributes, dataLength=$dataLength)"
}

/** An `addr` element (`address`, `type` 137 from / 151 to / 130 cc, `charset`). */
data class XmlAddr(
    val address: String,
    val type: String,
    val charset: String = "106",
)
