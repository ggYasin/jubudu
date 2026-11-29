package app.jubudu.data.backup.xml

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PushbackInputStream
import java.io.Reader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The record that was being read when reading stopped (never yielded): enough to tell what to clean up. */
class PartialRecord(
    /** `sms` or `mms`. */
    val kind: String,
    /** Attributes parsed so far (for an `mms`, the root attributes of the record). */
    val attributes: Map<String, String>,
    /** Attributes of the `part` that was open, when the failure was inside one (those before `data`). */
    val partAttributes: Map<String, String>?,
    /** Ordinal of the record (0-based, counting yielded records before it). */
    val recordIndex: Int,
)

/** Base of the reader's own errors; [partial] identifies a record cut in the middle. */
open class BackupReadException(
    message: String,
    cause: Throwable? = null,
    val partial: PartialRecord? = null,
) : IOException(message, cause) {
    internal open fun withPartial(p: PartialRecord): BackupReadException = BackupReadException(message ?: "", cause, p)
}

/** The input ended inside an element (a file cut short). */
class TruncatedBackupException(
    message: String,
    partial: PartialRecord? = null,
) : BackupReadException(message, null, partial) {
    override fun withPartial(p: PartialRecord): BackupReadException = TruncatedBackupException(message ?: "", p)
}

/** The input is not a backup file this reader supports (wrong root, UTF-16, invalid UTF-8). */
class InvalidBackupException(
    message: String,
    cause: Throwable? = null,
) : BackupReadException(message, cause)

/** A `data` attribute larger than the in-memory limit was met and no data sink was given. */
class DataSinkRequiredException(
    message: String,
    partial: PartialRecord? = null,
) : BackupReadException(message, null, partial) {
    override fun withPartial(p: PartialRecord): BackupReadException = DataSinkRequiredException(message ?: "", p)
}

/**
 * Streaming pull reader for the SMS Backup & Restore XML format. It has its
 * own small tokenizer instead of a platform XML parser on purpose: the format
 * needs leniency a strict parser refuses (legacy surrogate-pair character
 * references `&#55357;&#56832;`, truncated files, `data` attributes of many
 * megabytes that must not be materialised as a String), and it then runs on
 * the plain JVM in unit tests.
 *
 * Behaviour:
 * - Yields [XmlSms] and [XmlMms] one by one from [records]; only the current
 *   record is held in memory.
 * - Unknown attributes and elements are ignored (unknown `mms`/`part`
 *   attributes are kept in the maps). Comments, processing instructions,
 *   `DOCTYPE` and text are skipped. Missing `sms` attributes read as the
 *   literal [XML_NULL]. Attribute order is irrelevant.
 * - Numeric character references (decimal or hex); a reference below 65536 is
 *   one UTF-16 unit, so legacy surrogate-pair references decode correctly.
 *   Unknown or malformed references are kept as literal text. Literal CR, LF
 *   and TAB inside an attribute value read as a space (XML attribute rule).
 * - Part `data` is decoded from base64 as it is read. When [dataSink] returns
 *   a stream for the part's attributes (those parsed before `data`, which is
 *   last in files of this format), the bytes go there (the reader flushes and
 *   closes it), [XmlPart.data] is null and [XmlPart.dataLength] holds the
 *   count. EVERY restore path must pass a sink: without one the bytes are kept
 *   in memory only up to [maxBufferedDataBytes] (default 256 KiB); a larger
 *   `data` ends reading with a [DataSinkRequiredException] instead of
 *   exhausting the heap. If reading stops inside `data`, the sink is closed
 *   and [onAbortedData] is called with the part's attributes so the caller can
 *   delete the partial file.
 * - A file cut short yields every complete record, then ends; [error] holds a
 *   [TruncatedBackupException] whose [BackupReadException.partial] names the
 *   record that was cut. A record cut in the middle is not yielded. Any other
 *   read failure ends the sequence the same way.
 * - The root element must be `smses`; anything else (a call-log file, another
 *   XML document) sets [error] to an [InvalidBackupException] and yields
 *   nothing. Input must be UTF-8: UTF-16 and invalid UTF-8 are errors, not
 *   silently altered text.
 *
 * The reader does not close [input]; the caller does.
 */
class SmsBackupXmlReader(
    private val input: InputStream,
    private val maxBufferedDataBytes: Int = DEFAULT_MAX_BUFFERED_DATA,
    private val onAbortedData: ((partAttributes: Map<String, String>) -> Unit)? = null,
    private val dataSink: ((partAttributes: Map<String, String>) -> OutputStream?)? = null,
) {
    private val reader: Reader by lazy { openReader() }

    private fun openReader(): Reader {
        val pb = PushbackInputStream(input, 4)
        val head = ByteArray(4)
        var n = 0
        while (n < 4) {
            val r = pb.read(head, n, 4 - n)
            if (r < 0) break
            n += r
        }
        if (n > 0) pb.unread(head, 0, n)

        fun b(i: Int) = if (i < n) head[i].toInt() and 0xFF else -1
        val utf16 =
            (b(0) == 0xFE && b(1) == 0xFF) || (b(0) == 0xFF && b(1) == 0xFE) ||
                (b(0) == 0x00 && b(1) == 0x3C) || (b(0) == 0x3C && b(1) == 0x00)
        if (utf16) throw InvalidBackupException("the file is UTF-16; only UTF-8 backup files are supported")
        val decoder =
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
        return InputStreamReader(pb, decoder)
    }

    private val buf = CharArray(BUF_SIZE)
    private var pos = 0
    private var lim = 0
    private var eof = false
    private var started = false
    private var finished = false
    private var headerRead = false

    /** Root attributes; available after [readHeader] or the first [records] pull. Null when the root is absent. */
    var header: XmlBackupHeader? = null
        private set

    /** Why reading stopped early, or null when the file ended normally with `</smses>`. */
    var error: Throwable? = null
        private set

    /** Number of records yielded so far. */
    var recordCount: Int = 0
        private set

    /** Reads the root element (idempotent) and returns its attributes, or null if the file has none. */
    fun readHeader(): XmlBackupHeader? {
        if (!headerRead) {
            headerRead = true
            try {
                while (true) {
                    val tag = nextTag() ?: break
                    if (tag.kind == Kind.END) continue
                    if (tag.name != "smses") {
                        error =
                            if (tag.name == "calls") {
                                InvalidBackupException("this is a call-log backup (root <calls>), not an SMS backup")
                            } else {
                                InvalidBackupException("not an SMS backup file: root element is <${tag.name}>, expected <smses>")
                            }
                        break
                    }
                    val a = tag.attrs
                    header =
                        XmlBackupHeader(
                            count = a["count"]?.trim()?.toIntOrNull(),
                            backupSet = a["backup_set"],
                            backupDate = a["backup_date"]?.trim()?.toLongOrNull(),
                            type = a["type"],
                            jubuduFormat = a["jubudu_format"]?.trim()?.toIntOrNull(),
                        )
                    rootEmpty = tag.kind == Kind.EMPTY
                    break
                }
                if (header == null && error == null) error = TruncatedBackupException("no root element")
            } catch (e: IOException) {
                error = e
            }
        }
        return header
    }

    private var rootEmpty = false

    /** The records, once. Pulling past the end (or an error) ends the sequence; check [error] afterwards. */
    fun records(): Sequence<XmlRecord> {
        check(!started) { "records() can be called once" }
        started = true
        readHeader()
        return generateSequence { nextRecord() }
    }

    private fun nextRecord(): XmlRecord? {
        if (finished || header == null || error != null) return null
        if (rootEmpty) {
            finished = true
            return null
        }
        try {
            while (true) {
                val tag = nextTag()
                if (tag == null) {
                    finished = true
                    error = TruncatedBackupException("file ends before </smses>")
                    return null
                }
                when {
                    tag.kind == Kind.END -> {
                        if (tag.name == "smses") {
                            finished = true
                            return null
                        }
                    }

                    tag.name == "sms" -> {
                        if (tag.kind == Kind.START) skipElement("sms")
                        recordCount++
                        return XmlSms.fromAttributes(tag.attrs)
                    }

                    tag.name == "mms" -> {
                        val mms = readMms(tag)
                        recordCount++
                        return mms
                    }

                    else -> {
                        if (tag.kind == Kind.START) skipElement(tag.name)
                    }
                }
            }
        } catch (e: IOException) {
            finished = true
            error = enrich(e)
            return null
        }
    }

    /** Attaches the identity of the record that was being read to the reader's own errors. */
    private fun enrich(e: IOException): IOException {
        if (e !is BackupReadException || e.partial != null) return e
        val mms = curMmsAttrs
        val partial =
            when {
                mms != null -> PartialRecord("mms", mms, if (curTagName == "part") curTagAttrs else null, recordCount)
                curTagName == "sms" || curTagName == "mms" -> PartialRecord(curTagName!!, curTagAttrs ?: emptyMap(), null, recordCount)
                else -> null
            }
        return if (partial == null) e else e.withPartial(partial)
    }

    private var curMmsAttrs: Map<String, String>? = null
    private var curTagName: String? = null
    private var curTagAttrs: Map<String, String>? = null

    private fun readMms(open: Tag): XmlMms {
        curMmsAttrs = open.attrs
        val parts = ArrayList<XmlPart>()
        val addrs = ArrayList<XmlAddr>()
        if (open.kind == Kind.START) {
            while (true) {
                val tag = nextTag() ?: throw TruncatedBackupException("file ends inside <mms>")
                if (tag.kind == Kind.END) {
                    if (tag.name == "mms") break
                    continue
                }
                when (tag.name) {
                    "parts", "addrs" -> {
                        if (tag.kind == Kind.START) readGroup(tag.name, parts, addrs)
                    }

                    else -> {
                        if (tag.kind == Kind.START) skipElement(tag.name)
                    }
                }
            }
        }
        curMmsAttrs = null
        return XmlMms(open.attrs, parts, addrs)
    }

    private fun readGroup(
        group: String,
        parts: MutableList<XmlPart>,
        addrs: MutableList<XmlAddr>,
    ) {
        while (true) {
            val tag = nextTag() ?: throw TruncatedBackupException("file ends inside <$group>")
            if (tag.kind == Kind.END) {
                if (tag.name == group) return
                continue
            }
            when (tag.name) {
                "part" -> {
                    parts += tag.toPart()
                    if (tag.kind == Kind.START) skipElement("part")
                }

                "addr" -> {
                    addrs +=
                        XmlAddr(
                            address = tag.attrs["address"] ?: XML_NULL,
                            type = tag.attrs["type"] ?: XML_NULL,
                            charset = tag.attrs["charset"] ?: XML_NULL,
                        )
                    if (tag.kind == Kind.START) skipElement("addr")
                }

                else -> {
                    if (tag.kind == Kind.START) skipElement(tag.name)
                }
            }
        }
    }

    private fun Tag.toPart(): XmlPart {
        val attrs = attrs
        return if (partHadData) {
            XmlPart(attrs, partData, null, partDataLength, true)
        } else {
            XmlPart(attrs)
        }
    }

    private enum class Kind { START, END, EMPTY }

    private class Tag(
        val name: String,
        val kind: Kind,
        val attrs: Map<String, String>,
    ) {
        var partHadData = false
        var partData: ByteArray? = null
        var partDataLength = -1L
    }

    /** Skips to the end tag matching an already consumed start tag of [name], nesting included. */
    private fun skipElement(name: String) {
        var depth = 1
        while (depth > 0) {
            val tag = nextTag() ?: throw TruncatedBackupException("file ends inside <$name>")
            when (tag.kind) {
                Kind.START -> depth++
                Kind.END -> depth--
                Kind.EMPTY -> Unit
            }
        }
    }

    // ---- tokenizer --------------------------------------------------------

    /** Ensures at least [n] chars are buffered if the input has them; returns how many are. */
    private fun ensure(n: Int): Int {
        if (lim - pos >= n || eof) return lim - pos
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, lim - pos)
            lim -= pos
            pos = 0
        }
        while (lim < n && !eof) {
            val r =
                try {
                    reader.read(buf, lim, buf.size - lim)
                } catch (e: CharacterCodingException) {
                    throw InvalidBackupException("the file is not valid UTF-8", e)
                }
            if (r < 0) eof = true else lim += r
        }
        return lim - pos
    }

    private fun peek(): Int = if (ensure(1) > 0) buf[pos].code else -1

    private fun next(): Int = if (ensure(1) > 0) buf[pos++].code else -1

    private fun startsWith(s: String): Boolean {
        if (ensure(s.length) < s.length) return false
        for (i in s.indices) if (buf[pos + i] != s[i]) return false
        return true
    }

    private fun skipUntil(terminator: String) {
        while (true) {
            if (ensure(terminator.length) < terminator.length) throw TruncatedBackupException("file ends inside markup")
            if (startsWith(terminator)) {
                pos += terminator.length
                return
            }
            pos++
        }
    }

    private var first = true

    /** Next start, end or empty tag; null at a clean end of input. Everything else is skipped. */
    private fun nextTag(): Tag? {
        if (first) {
            first = false
            if (peek() == 0xFEFF) pos++
        }
        while (true) {
            val c = next()
            if (c < 0) return null
            if (c != '<'.code) continue
            when {
                startsWith("!--") -> {
                    pos += 3
                    skipUntil("-->")
                }

                startsWith("![CDATA[") -> {
                    pos += 8
                    skipUntil("]]>")
                }

                startsWith("?") -> {
                    pos += 1
                    skipUntil("?>")
                }

                startsWith("!") -> {
                    pos += 1
                    skipDeclaration()
                }

                startsWith("/") -> {
                    pos += 1
                    val name = readName()
                    skipUntil(">")
                    return Tag(name, Kind.END, emptyMap())
                }

                else -> {
                    return readStartTag()
                }
            }
        }
    }

    private fun skipDeclaration() {
        var depth = 0
        var quote = -1
        while (true) {
            val c = next()
            if (c < 0) throw TruncatedBackupException("file ends inside a declaration")
            if (quote >= 0) {
                if (c == quote) quote = -1
                continue
            }
            if (c == '"'.code || c == '\''.code) quote = c
            if (c == '['.code) depth++
            if (c == ']'.code) depth--
            if (c == '>'.code && depth <= 0) return
        }
    }

    private fun isNameChar(c: Int) = c >= 0 && !c.toChar().isWhitespace() && c != '='.code && c != '>'.code && c != '/'.code

    private fun readName(): String {
        val sb = StringBuilder()
        while (isNameChar(peek())) sb.append(next().toChar())
        return sb.toString()
    }

    private fun skipWhitespace() {
        while (peek().let { it >= 0 && it.toChar().isWhitespace() }) pos++
    }

    private fun readStartTag(): Tag {
        val name = readName()
        val attrs = LinkedHashMap<String, String>()
        curTagName = name
        curTagAttrs = attrs
        var hadData = false
        var data: ByteArray? = null
        var dataLength = -1L
        while (true) {
            skipWhitespace()
            val c = peek()
            if (c < 0) throw TruncatedBackupException("file ends inside <$name>")
            if (c == '>'.code) {
                pos++
                return finish(Tag(name, Kind.START, attrs), hadData, data, dataLength)
            }
            if (c == '/'.code) {
                pos++
                skipWhitespace()
                if (peek() == '>'.code) {
                    pos++
                } else if (peek() < 0) {
                    throw TruncatedBackupException("file ends inside <$name>")
                }
                return finish(Tag(name, Kind.EMPTY, attrs), hadData, data, dataLength)
            }
            val attrName = readName()
            if (attrName.isEmpty()) {
                pos++ // stray character: tolerate
                continue
            }
            skipWhitespace()
            if (peek() != '='.code) {
                attrs[attrName] = attrName // valueless attribute, as lenient HTML-ish writers produce
                continue
            }
            pos++
            skipWhitespace()
            val quote = peek()
            if (quote != '"'.code && quote != '\''.code) {
                // unquoted value: read to whitespace or tag end
                val sb = StringBuilder()
                while (peek().let { it >= 0 && !it.toChar().isWhitespace() && it != '>'.code }) sb.append(next().toChar())
                attrs[attrName] = sb.toString()
                continue
            }
            pos++
            if (name == "part" && attrName == "data") {
                val partAttrs = LinkedHashMap(attrs)
                val sink = dataSink?.invoke(partAttrs)
                if (sink != null) {
                    val out = BufferedOutputStream(sink, 16384)
                    val decoder = XmlText.Base64Decoder(out)
                    var ok = false
                    try {
                        readAttrValue(quote) { decoder.feed(it) }
                        out.flush()
                        ok = true
                    } finally {
                        try {
                            out.close()
                        } catch (e: IOException) {
                            if (ok) throw e
                        }
                        if (!ok) onAbortedData?.invoke(partAttrs)
                    }
                    data = null
                    dataLength = decoder.bytesWritten
                } else {
                    val bytes = CappedBytes(maxBufferedDataBytes)
                    val decoder = XmlText.Base64Decoder(bytes)
                    readAttrValue(quote) { decoder.feed(it) }
                    data = bytes.toByteArray()
                    dataLength = decoder.bytesWritten
                }
                hadData = true
            } else {
                val sb = StringBuilder()
                readAttrValue(quote) { sb.append(it) }
                attrs[attrName] = sb.toString()
            }
        }
    }

    /** In-memory data buffer with a hard limit: beyond it a sink is required. */
    private class CappedBytes(
        private val limit: Int,
    ) : ByteArrayOutputStream() {
        private fun check(extra: Int) {
            if (count + extra > limit) {
                throw DataSinkRequiredException(
                    "a part has more than $limit bytes of data and no data sink was given: pass dataSink to SmsBackupXmlReader",
                )
            }
        }

        override fun write(b: Int) {
            check(1)
            super.write(b)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            check(len)
            super.write(b, off, len)
        }
    }

    private fun finish(
        tag: Tag,
        hadData: Boolean,
        data: ByteArray?,
        dataLength: Long,
    ): Tag {
        tag.partHadData = hadData
        tag.partData = data
        tag.partDataLength = dataLength
        curTagName = null
        curTagAttrs = null
        return tag
    }

    private inline fun readAttrValue(
        quote: Int,
        emit: (Char) -> Unit,
    ) {
        while (true) {
            val c = next()
            if (c < 0) throw TruncatedBackupException("file ends inside an attribute value")
            when (c) {
                quote -> return
                '&'.code -> readEntity(emit)
                '\r'.code, '\n'.code, '\t'.code -> emit(' ')
                else -> emit(c.toChar())
            }
        }
    }

    private inline fun readEntity(emit: (Char) -> Unit) {
        // '&' was consumed. Look ahead for ';' within a short window.
        val avail = ensure(MAX_ENTITY)
        var end = -1
        for (i in 0 until minOf(avail, MAX_ENTITY)) {
            val ch = buf[pos + i]
            if (ch == ';') {
                end = i
                break
            }
            if (ch == '&' || ch == '"' || ch == '\'' || ch == '<' || ch == '>') break
        }
        if (end < 0) {
            emit('&')
            return
        }
        val body = String(buf, pos, end)
        val cp: Int? =
            when {
                body == "amp" -> '&'.code
                body == "lt" -> '<'.code
                body == "gt" -> '>'.code
                body == "quot" -> '"'.code
                body == "apos" -> '\''.code
                body.startsWith("#x") || body.startsWith("#X") -> body.substring(2).toIntOrNull(16)
                body.startsWith("#") -> body.substring(1).toIntOrNull()
                else -> null
            }
        if (cp == null || cp < 0 || cp > Character.MAX_CODE_POINT) {
            emit('&')
            return
        }
        pos += end + 1
        if (cp < 0x10000) {
            emit(cp.toChar())
        } else {
            emit(Character.highSurrogate(cp))
            emit(Character.lowSurrogate(cp))
        }
    }

    companion object {
        /** Largest `data` the reader keeps in memory when no sink is given. */
        const val DEFAULT_MAX_BUFFERED_DATA = 256 * 1024
        private const val BUF_SIZE = 32768
        private const val MAX_ENTITY = 12
    }
}
