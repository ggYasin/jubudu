package app.jubudu.data.backup.xml

import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.util.TimeZone

/**
 * What a finished backup contains and what went wrong. A backup is COMPLETE
 * only when [isComplete]; anything else must be shown to the user and the file
 * must not replace an older good backup.
 */
class BackupWriteResult(
    /** `sms` and `mms` records written. */
    val writtenMessages: Int,
    /** Scheduled (not yet sent) messages left out on purpose: they belong to the extras side file. */
    val skippedScheduled: Int,
    /** Attachments whose bytes could not be opened: the part is in the file WITHOUT `data`. */
    val skippedAttachments: Int,
    /** Attachments that failed while streaming (or had another size than announced): `data` is a prefix or differs. */
    val truncatedAttachments: Int,
    /** Records whose text had characters cleaned (controls dropped, lone surrogates replaced by U+FFFD). */
    val sanitisedRecords: Int,
    /** Total number of errors; [errors] keeps the first ones. */
    val errorCount: Int,
    val errors: List<String>,
    /** `count` of the root element as finally written. */
    val declaredCount: Int,
) {
    /** True when every record and every attachment is in the file as given. */
    val isComplete: Boolean get() = errorCount == 0 && skippedAttachments == 0 && truncatedAttachments == 0

    override fun toString(): String =
        "BackupWriteResult(written=$writtenMessages, skippedScheduled=$skippedScheduled, skippedAttachments=$skippedAttachments, " +
            "truncatedAttachments=$truncatedAttachments, sanitised=$sanitisedRecords, errors=$errorCount)"
}

/** Thrown by [SmsBackupXmlWriter.close] when the backup is not complete; carries the [result]. */
class BackupIncompleteException(
    val result: BackupWriteResult,
) : IOException("backup is incomplete: $result ${result.errors.take(3)}")

/**
 * Streaming writer for the SMS Backup & Restore XML format (`smses` file).
 * Constant memory: records go straight to [output]; MMS attachment bytes are
 * streamed from an InputStream into base64 through one fixed buffer.
 *
 * The root element carries `count`:
 * - [count] known up front: written as is, checked at the end (a mismatch is an error in the result).
 * - [count] null: a fixed-width placeholder of [COUNT_WIDTH] zero-padded digits
 *   is rewritten in place when finishing. This needs a seekable
 *   [FileOutputStream] (a file or a SAF file descriptor) that is NOT in append
 *   mode; the stream may already be positioned (the count is rewritten at its
 *   position at open plus the bytes written). Seekability is probed when the
 *   writer is created: a pipe or any other stream throws [IllegalStateException]
 *   at once, so the caller can pass [count] instead. The rewrite is read back;
 *   if it did not take effect (append mode) the result carries an error.
 *
 * Failure handling (the file will be somebody's only backup):
 * - An attachment is opened and its first chunk read BEFORE anything of the
 *   part's `data` is written. If that fails the part is written without
 *   `data` (as the original does), and the failure is counted in
 *   [BackupWriteResult.skippedAttachments].
 * - A read failure part-way closes the attribute (valid base64 of a prefix)
 *   and is counted in [BackupWriteResult.truncatedAttachments].
 * - [finish] returns the [BackupWriteResult]. [close] without a prior [finish]
 *   throws [BackupIncompleteException] when the result is not complete, so
 *   `use {}` cannot hide a damaged backup. Output errors (disk full) are not
 *   swallowed: they propagate as IOException.
 *
 * The root carries `jubudu_format="1"`: files of this app read the literal
 * `null` of a body as text (a real SMS "null" survives); the original ignores
 * the unknown attribute. Output is always UTF-8 with the declaration the
 * original uses. All text is escaped and cleaned per [XmlText]. Scheduled
 * messages must not be passed in; count them with [skipScheduled].
 */
class SmsBackupXmlWriter(
    private val output: OutputStream,
    private val backupSet: String,
    private val backupDate: Long,
    private val type: String = "full",
    private val count: Int? = null,
    private val generator: String = "Jubudu",
    createdAt: Long = backupDate,
    timeZone: TimeZone = TimeZone.getDefault(),
) : Closeable {
    private val counting = CountingStream(output)
    private val writer = BufferedWriter(OutputStreamWriter(counting, Charsets.UTF_8), BUFFER_CHARS)
    private var placeholderOffset = -1L
    private var base = 0L
    private var closed = false
    private var result: BackupWriteResult? = null
    private var skippedScheduled = 0
    private var skippedAttachments = 0
    private var truncatedAttachments = 0
    private var sanitisedRecords = 0
    private var errorCount = 0
    private val errors = ArrayList<String>()
    private var recordDirty = false

    /** Number of records written so far. */
    var written: Int = 0
        private set

    init {
        require(count == null || count >= 0) { "count must not be negative" }
        if (count == null) {
            check(output is FileOutputStream) { "count was not given up front and the output is not a file: pass count" }
            base =
                try {
                    output.channel.position()
                } catch (e: IOException) {
                    throw IllegalStateException("count was not given up front and the output is not seekable: pass count", e)
                }
        }
        val stamp = XmlText.stamp(createdAt, timeZone.toZoneId())
        writer.write("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\r\n")
        writer.write("<!--File Created By ${XmlText.commentSafe(generator)} on $stamp-->\r\n")
        writer.write("<smses count=\"")
        if (count != null) {
            writer.write(count.toString())
        } else {
            writer.flush()
            placeholderOffset = base + counting.bytes
            writer.write("0".repeat(COUNT_WIDTH))
        }
        writer.write("\" backup_set=\"")
        XmlText.writeAttributeValue(writer, backupSet)
        writer.write("\" backup_date=\"$backupDate\" type=\"")
        XmlText.writeAttributeValue(writer, type)
        writer.write("\" jubudu_format=\"$FORMAT_VERSION\">\r\n")
    }

    /** Counts a scheduled message that was left out of the XML on purpose (it goes to the extras side file). */
    fun skipScheduled(n: Int = 1) {
        skippedScheduled += n
    }

    fun writeSms(sms: XmlSms) {
        check(!closed) { "writer is closed" }
        val attrs = sms.attributes()
        attrs.forEach { checkName(it.first) }
        writer.write("  <sms")
        for ((name, value) in attrs) attr(name, value)
        writer.write(" />\r\n")
        written++
        endRecord()
    }

    fun writeMms(mms: XmlMms) {
        check(!closed) { "writer is closed" }
        mms.attributes.keys.forEach { checkName(it) }
        mms.parts.forEach { p -> p.attributes.keys.forEach { checkName(it) } }
        val label = "mms date=${mms["date"]}"
        writer.write("  <mms")
        for ((name, value) in mms.attributes) attr(name, value)
        writer.write(">\r\n    <parts>\r\n")
        for (part in mms.parts) writePart(part, label)
        writer.write("    </parts>\r\n    <addrs>\r\n")
        for (a in mms.addrs) {
            writer.write("      <addr")
            attr("address", a.address)
            attr("type", a.type)
            attr("charset", a.charset)
            writer.write(" />\r\n")
        }
        writer.write("    </addrs>\r\n  </mms>\r\n")
        written++
        endRecord()
    }

    private fun endRecord() {
        if (recordDirty) sanitisedRecords++
        recordDirty = false
    }

    private fun addError(message: String) {
        errorCount++
        if (errors.size < MAX_ERRORS) errors += message
    }

    private fun writePart(
        part: XmlPart,
        label: String,
    ) {
        writer.write("      <part")
        for ((name, value) in part.attributes) if (name != "data") attr(name, value)
        val what = "$label part seq=${part["seq"]} ${part["cl"] ?: part["name"] ?: ""}".trim()
        val open = part.dataSource
        val bytes = part.data
        if (open != null) {
            // Open and read the first chunk BEFORE writing anything of data, so a failure leaves a clean part.
            var source: InputStream? = null
            var first: ByteArray? = null
            try {
                source = open()
                first = readFirstChunk(source)
            } catch (e: Exception) {
                try {
                    source?.close()
                } catch (_: IOException) {
                }
                skippedAttachments++
                addError("$what: attachment could not be read, written without data (${e.javaClass.simpleName})")
            }
            if (source != null && first != null) {
                // data is always the LAST attribute, double quoted, then " />" (see the format notes).
                writer.write(" data=\"")
                var total = -1L
                try {
                    total = XmlText.writeBase64(SequenceInputStream(ByteArrayInputStream(first), GuardedInput(source)), writer)
                } catch (e: SourceReadException) {
                    truncatedAttachments++
                    addError("$what: attachment failed while reading, data is a prefix (${e.message})")
                } finally {
                    try {
                        source.close()
                    } catch (_: IOException) {
                    }
                }
                writer.write("\"")
                if (total >= 0 && part.expectedSize >= 0 && total != part.expectedSize) {
                    truncatedAttachments++
                    addError("$what: attachment has $total bytes, expected ${part.expectedSize}")
                }
            }
        } else if (bytes != null) {
            writer.write(" data=\"")
            XmlText.writeBase64(bytes.inputStream(), writer)
            writer.write("\"")
        }
        writer.write(" />\r\n")
    }

    private fun readFirstChunk(source: InputStream): ByteArray {
        val buf = ByteArray(XmlText.CHUNK)
        var filled = 0
        var zero = 0
        while (filled < buf.size) {
            val r = source.read(buf, filled, buf.size - filled)
            if (r < 0) break
            if (r == 0) {
                if (++zero > 1000) throw IOException("the source keeps returning no data")
            } else {
                zero = 0
                filled += r
            }
        }
        return if (filled == buf.size) buf else buf.copyOf(filled)
    }

    private class GuardedInput(
        private val inner: InputStream,
    ) : InputStream() {
        override fun read(): Int =
            try {
                inner.read()
            } catch (e: Exception) {
                throw SourceReadException("read failed", e)
            }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int =
            try {
                inner.read(b, off, len)
            } catch (e: Exception) {
                throw SourceReadException("read failed", e)
            }
    }

    private fun checkName(name: String) {
        require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' || it == ':' }) {
            "bad attribute name"
        }
    }

    private fun attr(
        name: String,
        value: String,
    ) {
        if (XmlText.sanitize(value) !== value) recordDirty = true
        writer.write(" ")
        writer.write(name)
        writer.write("=\"")
        XmlText.writeAttributeValue(writer, value)
        writer.write("\"")
    }

    /**
     * Finishes the document, rewrites the count placeholder if needed, closes
     * [output] and returns the result. Idempotent. IO errors of the output
     * propagate.
     */
    fun finish(): BackupWriteResult {
        result?.let { return it }
        check(!closed) { "writer failed while finishing" }
        closed = true
        var failure: Throwable? = null
        try {
            writer.write("</smses>\r\n")
            writer.flush()
            if (count == null) {
                rewriteCount()
            } else if (written != count) {
                addError("count $count was announced but $written records were written")
            }
            val channel = (output as? FileOutputStream)?.channel
            // fsync only makes sense (and only works) on a seekable file; a pipe is left alone
            if (channel != null && runCatching { channel.position() }.isSuccess) {
                try {
                    channel.force(true)
                } catch (e: IOException) {
                    addError("the file could not be synced to storage (${e.message})")
                }
            }
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            try {
                writer.close()
            } catch (e: IOException) {
                if (failure == null) throw e else failure.addSuppressed(e)
            }
        }
        val r =
            BackupWriteResult(
                writtenMessages = written,
                skippedScheduled = skippedScheduled,
                skippedAttachments = skippedAttachments,
                truncatedAttachments = truncatedAttachments,
                sanitisedRecords = sanitisedRecords,
                errorCount = errorCount,
                errors = errors.toList(),
                declaredCount = count ?: written,
            )
        result = r
        return r
    }

    private fun rewriteCount() {
        val digits = written.toString().padStart(COUNT_WIDTH, '0')
        if (digits.length != COUNT_WIDTH) {
            addError("too many records for the count field")
            return
        }
        val channel = (output as FileOutputStream).channel
        val expectedEnd = base + counting.bytes
        val bytes = digits.toByteArray(Charsets.US_ASCII)
        channel.write(ByteBuffer.wrap(bytes), placeholderOffset)
        // A write channel cannot be read back. An append-mode stream ignores the position and adds
        // the digits at the end instead: the file is then longer than what was written.
        if (channel.size() != expectedEnd) {
            addError("the count could not be rewritten in place (is the stream in append mode?)")
        }
    }

    /** Finishes like [finish] and throws [BackupIncompleteException] when the backup is not complete. */
    override fun close() {
        if (closed) return
        val r = finish()
        if (!r.isComplete) throw BackupIncompleteException(r)
    }

    private class CountingStream(
        out: OutputStream,
    ) : FilterOutputStream(out) {
        var bytes = 0L

        override fun write(b: Int) {
            out.write(b)
            bytes++
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            out.write(b, off, len)
            bytes += len
        }
    }

    companion object {
        const val COUNT_WIDTH = 10
        const val FORMAT_VERSION = 1
        private const val BUFFER_CHARS = 8192
        private const val MAX_ERRORS = 100
    }
}
