package app.jubudu.data.backup.xml

import java.io.BufferedWriter
import java.io.Closeable
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Streaming writer for the SMS Backup & Restore XML format (`smses` file).
 * Constant memory: records go straight to [output]; MMS attachment bytes are
 * streamed from an InputStream into base64 through one fixed buffer.
 *
 * The root element carries `count`. Two ways to get it right (the original
 * writes the count before exporting and can be wrong):
 * - [count] known up front: it is written as is, and [close] checks it.
 * - [count] null: a fixed-width placeholder of [COUNT_WIDTH] zero-padded
 *   digits is written, and [close] rewrites it in place when [output] is a
 *   [FileOutputStream] (a file or a SAF file descriptor). On any other stream
 *   the placeholder cannot be rewritten, so [close] throws
 *   [IllegalStateException]: callers with a non-seekable stream must pass
 *   [count]. The reader accepts the zero-padded number (and never trusts
 *   `count` anyway).
 *
 * Output is always UTF-8 with the declaration the original uses. All text is
 * escaped per [XmlText]. [close] finishes the document and closes [output].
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
    private var closed = false

    /** Number of records written so far. */
    var written: Int = 0
        private set

    init {
        require(count == null || count >= 0) { "count must not be negative" }
        val stamp = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US).apply { this.timeZone = timeZone }.format(Date(createdAt))
        writer.write("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\r\n")
        writer.write("<!--File Created By ${XmlText.commentSafe(generator)} on $stamp-->\r\n")
        writer.write("<smses count=\"")
        if (count != null) {
            writer.write(count.toString())
        } else {
            writer.flush()
            placeholderOffset = counting.bytes
            writer.write("0".repeat(COUNT_WIDTH))
        }
        writer.write("\" backup_set=\"")
        XmlText.writeAttributeValue(writer, backupSet)
        writer.write("\" backup_date=\"$backupDate\" type=\"")
        XmlText.writeAttributeValue(writer, type)
        writer.write("\">\r\n")
    }

    fun writeSms(sms: XmlSms) {
        check(!closed) { "writer is closed" }
        writer.write("  <sms")
        for ((name, value) in sms.attributes()) attr(name, value)
        writer.write(" />\r\n")
        written++
    }

    fun writeMms(mms: XmlMms) {
        check(!closed) { "writer is closed" }
        writer.write("  <mms")
        for ((name, value) in mms.attributes) attr(name, value)
        writer.write(">\r\n    <parts>\r\n")
        for (part in mms.parts) writePart(part)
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
    }

    private fun writePart(part: XmlPart) {
        writer.write("      <part")
        for ((name, value) in part.attributes) if (name != "data") attr(name, value)
        val source = part.dataSource
        val bytes = part.data
        if (source != null) {
            // data is always the LAST attribute, double quoted, then " />" (see the format notes).
            writer.write(" data=\"")
            source().use { XmlText.writeBase64(it, writer) }
            writer.write("\"")
        } else if (bytes != null) {
            writer.write(" data=\"")
            XmlText.writeBase64(bytes.inputStream(), writer)
            writer.write("\"")
        }
        writer.write(" />\r\n")
    }

    private fun attr(
        name: String,
        value: String,
    ) {
        require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' || it == ':' }) {
            "bad attribute name"
        }
        writer.write(" ")
        writer.write(name)
        writer.write("=\"")
        XmlText.writeAttributeValue(writer, value)
        writer.write("\"")
    }

    /** Finishes the document, rewrites the count placeholder if needed, closes [output]. */
    override fun close() {
        if (closed) return
        closed = true
        writer.write("</smses>\r\n")
        writer.flush()
        try {
            if (count == null) {
                check(output is FileOutputStream) { "count was not given up front and the output is not seekable" }
                val digits = written.toString().padStart(COUNT_WIDTH, '0')
                check(digits.length == COUNT_WIDTH) { "too many records" }
                val channel = output.channel
                channel.position(placeholderOffset)
                channel.write(java.nio.ByteBuffer.wrap(digits.toByteArray(Charsets.US_ASCII)))
            } else {
                check(written == count) { "count $count was announced but $written records were written" }
            }
        } finally {
            writer.close()
        }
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
        private const val BUFFER_CHARS = 8192
    }
}
