package app.jubudu.data.backup.xml

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.Reader

/** The input ended inside an element (a file cut short). */
class TruncatedBackupException(
    message: String,
) : IOException(message)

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
 * - Part `data` is decoded from base64 as it is read. By default it lands in
 *   [XmlPart.data]; when [dataSink] returns a stream for the part's attributes
 *   (those parsed before `data`, which is last in files of this format), the
 *   bytes go there instead (the reader flushes and closes it), [XmlPart.data]
 *   is null and [XmlPart.dataLength] holds the count.
 * - A file cut short yields every complete record, then ends; [error] holds a
 *   [TruncatedBackupException]. A record cut in the middle is not yielded.
 *   Any other read failure ends the sequence the same way.
 *
 * The reader does not close [input]; the caller does.
 */
class SmsBackupXmlReader(
    input: InputStream,
    private val dataSink: ((partAttributes: Map<String, String>) -> OutputStream?)? = null,
) {
    private val reader: Reader = InputStreamReader(input, Charsets.UTF_8)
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
                    val a = tag.attrs
                    header =
                        XmlBackupHeader(
                            count = a["count"]?.trim()?.toIntOrNull(),
                            backupSet = a["backup_set"],
                            backupDate = a["backup_date"]?.trim()?.toLongOrNull(),
                            type = a["type"],
                        )
                    rootEmpty = tag.kind == Kind.EMPTY
                    break
                }
                if (header == null) error = TruncatedBackupException("no root element")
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
            error = e
            return null
        }
    }

    private fun readMms(open: Tag): XmlMms {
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
            val r = reader.read(buf, lim, buf.size - lim)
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
        while (true) {
            val c = next()
            if (c < 0) throw TruncatedBackupException("file ends inside a declaration")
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
                val sink = dataSink?.invoke(attrs)
                val bytes = if (sink == null) ByteArrayOutputStream() else null
                val out = sink?.let { BufferedOutputStream(it, 16384) } ?: bytes!!
                val decoder = XmlText.Base64Decoder(out)
                readAttrValue(quote) { decoder.feed(it) }
                out.flush()
                if (sink != null) out.close()
                hadData = true
                data = bytes?.toByteArray()
                dataLength = decoder.bytesWritten
            } else {
                val sb = StringBuilder()
                readAttrValue(quote) { sb.append(it) }
                attrs[attrName] = sb.toString()
            }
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
        private const val BUF_SIZE = 32768
        private const val MAX_ENTITY = 12
    }
}
