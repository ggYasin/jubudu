package app.jubudu.data.backup.xml

import java.io.InputStream
import java.io.Writer

/**
 * Escaping and base64 helpers of the backup XML writer.
 *
 * Escaping rules (the original app, with its two bugs fixed):
 * - `& < > "` become `&amp; &lt; &gt; &quot;`; TAB, LF and CR become
 *   `&#9; &#10; &#13;` so line breaks survive an attribute value.
 * - A surrogate pair (emoji and every other astral character) becomes ONE
 *   decimal character reference of the code point, as the original does.
 * - Other C0 controls (U+0000..U+001F) are illegal in XML 1.0; the original
 *   silently drops them and so do we, so the file stays well-formed.
 * - Original bug fixed: a lone surrogate corrupts the original's output. We
 *   write U+FFFD for it (just that character), never touching the next one.
 *   U+FFFE/U+FFFF are dropped. See [sanitize].
 * - Everything else is written literally (Persian text stays readable).
 */

internal object XmlText {
    /**
     * `dd/MM/yyyy HH:mm:ss` (the original's header stamp) built from fields:
     * it is a machine format and must not go through the clock-preference resolver
     * (and the contract test keeps clock patterns out of other files).
     */
    fun stamp(
        millis: Long,
        zone: java.time.ZoneId,
    ): String {
        val t =
            java.time.Instant
                .ofEpochMilli(millis)
                .atZone(zone)

        fun two(n: Int) = n.toString().padStart(2, '0')

        return "${two(t.dayOfMonth)}/${two(t.monthValue)}/${t.year.toString().padStart(4, '0')} " +
            "${two(t.hour)}:${two(t.minute)}:${two(t.second)}"
    }

    /**
     * The character cleaning the file format needs, as a pure function: C0
     * controls other than TAB/LF/CR and U+FFFE/U+FFFF are dropped, an unpaired
     * surrogate becomes U+FFFD (so the user can see something was there). The
     * writer applies it to everything it writes and duplicate detection
     * applies it to both sides of a comparison, so a body that was cleaned in
     * the file still matches the original row. Returns [value] itself (same
     * instance) when nothing needs cleaning.
     */
    fun sanitize(value: String): String {
        val n = value.length
        var sb: StringBuilder? = null
        var i = 0
        while (i < n) {
            val c = value[i]
            var keep = true
            var replacement: Char? = null
            var skipNext = false
            when {
                c.code < 0x20 && c != '\t' && c != '\n' && c != '\r' -> {
                    keep = false
                }

                Character.isHighSurrogate(c) -> {
                    if (i + 1 < n && Character.isLowSurrogate(value[i + 1])) {
                        skipNext = true
                    } else {
                        keep = false
                        replacement = REPLACEMENT
                    }
                }

                Character.isLowSurrogate(c) -> {
                    keep = false
                    replacement = REPLACEMENT
                }

                c == '\uFFFE' || c == '\uFFFF' -> {
                    keep = false
                }
            }
            if (!keep && sb == null) sb = StringBuilder(n).append(value, 0, i)
            if (sb != null) {
                if (keep) {
                    sb.append(c)
                    if (skipNext) sb.append(value[i + 1])
                } else if (replacement != null) {
                    sb.append(replacement)
                }
            }
            if (skipNext) i++
            i++
        }
        return sb?.toString() ?: value
    }

    private const val REPLACEMENT = '\uFFFD'

    /** Writes [value] (after [sanitize]) as attribute text; see the class notes for the table. */
    fun writeAttributeValue(
        out: Writer,
        value: String,
    ) {
        val clean = sanitize(value)
        var i = 0
        val n = clean.length
        while (i < n) {
            val c = clean[i]
            when {
                c == '&' -> {
                    out.write("&amp;")
                }

                c == '<' -> {
                    out.write("&lt;")
                }

                c == '>' -> {
                    out.write("&gt;")
                }

                c == '"' -> {
                    out.write("&quot;")
                }

                c == '\t' -> {
                    out.write("&#9;")
                }

                c == '\n' -> {
                    out.write("&#10;")
                }

                c == '\r' -> {
                    out.write("&#13;")
                }

                Character.isHighSurrogate(c) -> {
                    // sanitize() guarantees a low surrogate follows
                    out.write("&#")
                    out.write(Character.toCodePoint(c, clean[i + 1]).toString())
                    out.write(";")
                    i++
                }

                else -> {
                    out.write(c.code)
                }
            }
            i++
        }
    }

    /** Text safe inside an XML comment (no `--`, no trailing `-`, no controls). */
    fun commentSafe(text: String): String {
        val sb = StringBuilder()
        for (c in text) {
            if (c.code < 0x20 || Character.isSurrogate(c) || c == '\uFFFE' || c == '\uFFFF') continue
            sb.append(c)
        }
        var s = sb.toString()
        while (s.contains("--")) s = s.replace("--", "- ")
        return s.trimEnd('-', ' ')
    }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * Streams [input] as standard base64 (no line breaks, `=` padding) into
     * [out] using one fixed 24 KiB buffer; returns the number of bytes read.
     */
    fun writeBase64(
        input: InputStream,
        out: Writer,
    ): Long {
        val buf = ByteArray(CHUNK) // multiple of 3
        var total = 0L
        val chars = CharArray(CHUNK / 3 * 4)
        while (true) {
            var filled = 0
            var zeroReads = 0
            while (filled < buf.size) {
                val r = input.read(buf, filled, buf.size - filled)
                if (r < 0) break
                if (r == 0) {
                    if (++zeroReads > MAX_ZERO_READS) throw SourceReadException("the source keeps returning no data")
                } else {
                    zeroReads = 0
                    filled += r
                }
            }
            if (filled == 0) break
            total += filled
            var ci = 0
            var i = 0
            while (i + 2 < filled) {
                val v = (buf[i].toInt() and 0xFF shl 16) or (buf[i + 1].toInt() and 0xFF shl 8) or (buf[i + 2].toInt() and 0xFF)
                chars[ci++] = B64[v shr 18 and 63]
                chars[ci++] = B64[v shr 12 and 63]
                chars[ci++] = B64[v shr 6 and 63]
                chars[ci++] = B64[v and 63]
                i += 3
            }
            val rest = filled - i
            if (rest == 1) {
                val v = buf[i].toInt() and 0xFF shl 16
                chars[ci++] = B64[v shr 18 and 63]
                chars[ci++] = B64[v shr 12 and 63]
                chars[ci++] = '='
                chars[ci++] = '='
            } else if (rest == 2) {
                val v = (buf[i].toInt() and 0xFF shl 16) or (buf[i + 1].toInt() and 0xFF shl 8)
                chars[ci++] = B64[v shr 18 and 63]
                chars[ci++] = B64[v shr 12 and 63]
                chars[ci++] = B64[v shr 6 and 63]
                chars[ci++] = '='
            }
            out.write(chars, 0, ci)
            if (filled < buf.size) break
        }
        return total
    }

    /** Incremental base64 decoder: feed characters, receive bytes. Whitespace and padding are tolerated. */
    class Base64Decoder(
        private val sink: java.io.OutputStream,
    ) {
        private var acc = 0
        private var bits = 0
        var bytesWritten = 0L
            private set

        fun feed(c: Char) {
            val v =
                when (c) {
                    in 'A'..'Z' -> c - 'A'
                    in 'a'..'z' -> c - 'a' + 26
                    in '0'..'9' -> c - '0' + 52
                    '+', '-' -> 62
                    '/', '_' -> 63
                    else -> return // padding, whitespace, junk
                }
            acc = acc shl 6 or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                sink.write(acc shr bits and 0xFF)
                bytesWritten++
                acc = acc and ((1 shl bits) - 1)
            }
        }
    }

    const val CHUNK = 24 * 1024
    private const val MAX_ZERO_READS = 1000
}

/** Reading an attachment's bytes failed (or stalled): the cause is the SOURCE, not the output. */
internal class SourceReadException(
    message: String,
    cause: Throwable? = null,
) : java.io.IOException(message, cause)
