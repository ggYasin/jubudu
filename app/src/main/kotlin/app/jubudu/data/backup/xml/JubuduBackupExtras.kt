package app.jubudu.data.backup.xml

import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.MessageEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/*
 * SIDE FILE `JubuduBackupExtras` (design, pure Kotlin, not wired into the app yet).
 *
 * The SMS Backup & Restore XML cannot carry what only this app knows. It goes
 * to a JSON-lines file next to the XML (same base name, extension `.jubudu.jsonl`):
 *
 *   line 1      {"format":"jubudu-extras","version":1,"backupSet":"..."}   (header, optional on read)
 *   other lines one [MessageExtras] object per message that has anything to carry
 *
 * Lines are keyed by a CONTENT KEY ([ExtrasKey]) so the file works with no ids
 * of this phone: `s:<date ms>:<address>:<body hash>` for an SMS, `m:<m_id>` for
 * an MMS (the deterministic id the XML writer gives every MMS), and
 * `x:<hash>` for scheduled messages, which are NOT in the XML at all and are
 * carried in full in [MessageExtras.scheduled].
 *
 * Reading is lenient (unknown fields ignored, a bad line is counted and
 * skipped, a half-written last line is reported); files without the extras
 * restore fine, just without categories. Fields not yet present in the entity
 * (for example [MessageExtras.userCategory]) are optional.
 */

/** A scheduled message in full (it has no XML record). Attachment metadata only: bytes are not in the side file. */
@Serializable
data class ScheduledExtra(
    val sender: String,
    val body: String,
    val timestamp: Long,
    val scheduledAt: Long,
    val subscriptionId: Int? = null,
    val category: String? = null,
    val subCategory: String? = null,
    val mmsRecipients: String? = null,
    val attachments: List<ExtraAttachment> = emptyList(),
)

@Serializable
data class ExtraAttachment(
    val mimeType: String,
    val fileName: String,
    val sizeBytes: Long,
)

/** What one message carries beyond the XML. Every field except [key] is optional. */
@Serializable
data class MessageExtras(
    val key: String,
    val category: String? = null,
    val subCategory: String? = null,
    /** The user's manual category choice, when the entity has one (not on this branch yet). */
    val userCategory: String? = null,
    /** When the user made the manual choice; restore keeps the order of the choices (F23). */
    val userCategoryAt: Long? = null,
    val archived: Boolean? = null,
    val blocked: Boolean? = null,
    /** Recycle-bin state: the time the user deleted the message. */
    val deletedAt: Long? = null,
    val providerDeletePending: Boolean? = null,
    val subscriptionId: Int? = null,
    val sendFailureReason: String? = null,
    val deliveredAt: Long? = null,
    /** `PENDING`, `DOWNLOADED` or `FAILED` (name of the entity's MmsStatus). */
    val mmsStatus: String? = null,
    val mmsContentLocation: String? = null,
    val scheduled: ScheduledExtra? = null,
) {
    /** True when there is nothing to carry beyond the key. */
    fun isEmpty(): Boolean = copy(key = "") == EMPTY_EXTRAS
}

private val EMPTY_EXTRAS = MessageExtras(key = "")

/** Content keys; equal for a message and its restored copy. */
object ExtrasKey {
    private fun addressKey(a: String): String {
        val folded = DuplicateDetection.normalizeDigits(a).filterNot { it == '-' || it == '+' || it == '(' || it == ')' || it == ' ' }
        // phone-like: compare the last 9 digits, so +98..., 0... and bare forms agree
        return if (folded.isNotEmpty() && folded.all { it.isDigit() }) folded.takeLast(9) else folded
    }

    private fun hex(v: Long) =
        java.lang.Long
            .toHexString(v)
            .padStart(16, '0')

    fun forSms(
        dateMs: Long,
        address: String,
        body: String,
    ): String = "s:$dateMs:${addressKey(address)}:${hex(DuplicateDetection.bodyHash(body))}"

    fun forMms(messageId: String): String = "m:$messageId"

    fun forScheduled(
        sender: String,
        scheduledAt: Long,
        body: String,
    ): String = "x:$scheduledAt:${addressKey(sender)}:${hex(DuplicateDetection.bodyHash(body))}"

    /** Key of a message read from a backup, or null for an MMS without `m_id`. */
    fun of(m: RestoredMessage): String? =
        if (m.isMms) {
            m.mmsMessageId?.let { forMms(it) }
        } else {
            forSms(m.date, m.addresses.joinToString("~"), m.body)
        }
}

object ExtrasBuilder {
    /**
     * Extras of a live message, or null when there is nothing to carry. [attachments] is needed
     * for an MMS (its key is the deterministic `m_id`). Scheduled messages come out as a
     * standalone entry with [MessageExtras.scheduled]. [userCategory] is the manual choice
     * when the app has one.
     */
    fun forMessage(
        m: MessageEntity,
        attachments: List<AttachmentEntity> = emptyList(),
        isMms: Boolean = false,
        userCategory: String? = m.userCategory?.name,
    ): MessageExtras? {
        if (m.deliveryStatus == app.jubudu.data.db.DeliveryStatus.SCHEDULED) {
            val scheduledAt = m.scheduledAt ?: m.timestamp
            return MessageExtras(
                key = ExtrasKey.forScheduled(m.sender, scheduledAt, m.body),
                scheduled =
                    ScheduledExtra(
                        sender = m.sender,
                        body = m.body,
                        timestamp = m.timestamp,
                        scheduledAt = scheduledAt,
                        subscriptionId = m.subscriptionId,
                        category = m.category.name,
                        subCategory = m.subCategory?.name,
                        mmsRecipients = m.mmsRecipients,
                        attachments = attachments.map { ExtraAttachment(it.mimeType, it.fileName, it.sizeBytes) },
                    ),
            )
        }
        val key =
            if (isMms) {
                ExtrasKey.forMms(
                    BackupXmlMapping.mmsDeterministicId(
                        m,
                        attachments.map { BackupXmlMapping.AttachmentInput(it) { throw IllegalStateException("not opened") } },
                        mmsAddress(m),
                    ),
                )
            } else {
                ExtrasKey.forSms(m.timestamp, m.sender, m.body)
            }
        val e =
            MessageExtras(
                key = key,
                category = m.category.name,
                subCategory = m.subCategory?.name,
                userCategory = userCategory,
                userCategoryAt = if (userCategory != null) m.userCategoryAt else null,
                archived = m.isArchived.takeIf { it },
                blocked = m.isBlockedSender.takeIf { it },
                deletedAt = m.deletedAt,
                providerDeletePending = m.providerDeletePending.takeIf { it },
                subscriptionId = m.subscriptionId,
                sendFailureReason = m.sendFailureReason,
                deliveredAt = m.deliveredAt,
                mmsStatus = m.mmsStatus?.name,
                mmsContentLocation = m.mmsContentLocation,
            )
        return e
    }

    private fun mmsAddress(m: MessageEntity): String {
        val r = BackupXmlMapping.recipientsOf(m)
        return if (m.isOutgoing && r.size > 1) r.joinToString("~") else m.sender
    }
}

private val extrasJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

/** The header keeps its default fields (format, version): they identify the file. */
private val headerJson =
    Json {
        encodeDefaults = true
        explicitNulls = false
    }

@Serializable
private data class ExtrasHeader(
    val format: String = "jubudu-extras",
    val version: Int = 1,
    val backupSet: String? = null,
)

/** Writes the side file: header line, then one JSON line per [MessageExtras] that is not empty. */
class JubuduExtrasWriter(
    output: OutputStream,
    backupSet: String? = null,
) : Closeable {
    private val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
    private var closed = false

    /** Number of entries written. */
    var written: Int = 0
        private set

    init {
        writer.write(headerJson.encodeToString(ExtrasHeader(backupSet = backupSet)))
        writer.write("\n")
    }

    /** Writes [extras]; an entry with nothing to carry is skipped (returns false). */
    fun write(extras: MessageExtras): Boolean {
        check(!closed) { "writer is closed" }
        if (extras.isEmpty()) return false
        writer.write(extrasJson.encodeToString(extras)) // JSON escapes newlines: one line per entry
        writer.write("\n")
        written++
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        writer.close()
    }
}

/** Reads the side file. [entries] is a one-shot sequence; check [problems] afterwards. */
class JubuduExtrasReader(
    input: InputStream,
) {
    private val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
    private var used = false

    /** Header of the file when present. */
    var backupSet: String? = null
        private set

    /** Descriptions of lines that were skipped (bad JSON, unknown format version) and of a cut last line. */
    val problems = ArrayList<String>()

    fun entries(): Sequence<MessageExtras> {
        check(!used) { "entries() can be called once" }
        used = true
        var lineNo = 0
        return sequence {
            while (true) {
                val line =
                    try {
                        reader.readLine()
                    } catch (e: IOException) {
                        problems += "read error after line $lineNo: ${e.message}"
                        null
                    } ?: break
                lineNo++
                if (line.isBlank()) continue
                val element =
                    try {
                        extrasJson.parseToJsonElement(line) as? kotlinx.serialization.json.JsonObject
                    } catch (e: Exception) {
                        null
                    }
                if (element == null) {
                    problems += "line $lineNo is not a JSON object (a cut file?)"
                    continue
                }
                if (element["format"] != null) {
                    val h = runCatching { extrasJson.decodeFromJsonElement(ExtrasHeader.serializer(), element) }.getOrNull()
                    if (h != null && h.format == "jubudu-extras") {
                        if (h.version > 1) problems += "extras version ${h.version} is newer than this reader; fields may be missing"
                        backupSet = h.backupSet
                    } else {
                        problems += "line $lineNo: unknown header"
                    }
                    continue
                }
                val e = runCatching { extrasJson.decodeFromJsonElement(MessageExtras.serializer(), element) }.getOrNull()
                if (e == null) {
                    problems += "line $lineNo: not a valid entry"
                    continue
                }
                yield(e)
            }
        }
    }
}

/** A restored message with the extras that belong to it (null when none). */
class RestoredWithExtras(
    val message: RestoredMessage,
    val extras: MessageExtras?,
)

/**
 * Index over the side file for restore: [attach] finds the extras of a restored message by
 * content key. Scheduled entries are not attached to any message: take them from [scheduled].
 */
class ExtrasIndex(
    entries: Sequence<MessageExtras>,
) {
    private val byKey = HashMap<String, MessageExtras>()

    /** Scheduled messages to recreate in the scheduler (they have no XML record). */
    val scheduled = ArrayList<MessageExtras>()

    /** Entries that had a key already seen (the later one wins; reported so a restore can log it). */
    var duplicateKeys: Int = 0
        private set

    init {
        for (e in entries) {
            if (e.scheduled != null) {
                scheduled += e
            } else if (byKey.put(e.key, e) != null) {
                duplicateKeys++
            }
        }
    }

    val size: Int get() = byKey.size

    fun attach(m: RestoredMessage): MessageExtras? = ExtrasKey.of(m)?.let { byKey[it] }

    fun attachAll(messages: Sequence<RestoredMessage>): Sequence<RestoredWithExtras> = messages.map { RestoredWithExtras(it, attach(it)) }

    /** Keys that no restored message has claimed so far: extras whose message is not in the XML. */
    fun unclaimed(claimed: Set<String>): List<MessageExtras> = byKey.values.filter { it.key !in claimed }
}
