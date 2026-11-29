package app.jubudu.data.backup.xml

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Random
import java.util.TimeZone

class SmsBackupXmlWriterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val utc = TimeZone.getTimeZone("UTC")

    private fun sms(
        body: String,
        i: Int = 1,
    ) = XmlSms(
        address = "+98900000" + (i % 100000).toString().padStart(4, '0'),
        date = (1767200000000L + i).toString(),
        type = if (i % 2 == 0) "2" else "1",
        body = body,
        dateSent = (1767200000000L + i - 2).toString(),
        subId = "1",
    )

    private fun write(
        count: Int?,
        block: (SmsBackupXmlWriter) -> Unit,
    ): String {
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "set-0001", 1767261600000L, count = count ?: 0, timeZone = utc).use(block)
        return out.toString("UTF-8")
    }

    @Test
    fun exactGoldenOutput() {
        val text =
            write(1) {
                it.writeSms(sms("a\nb\t\"c\" & <d> 😀 س", 1))
            }
        val expected =
            "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\r\n" +
                "<!--File Created By Jubudu on 01/01/2026 10:00:00-->\r\n" +
                "<smses count=\"1\" backup_set=\"set-0001\" backup_date=\"1767261600000\" type=\"full\" jubudu_format=\"1\">\r\n" +
                "  <sms protocol=\"0\" address=\"+989000000001\" date=\"1767200000001\" type=\"1\" subject=\"null\" " +
                "body=\"a&#10;b&#9;&quot;c&quot; &amp; &lt;d&gt; &#128512; س\" toa=\"null\" sc_toa=\"null\" " +
                "service_center=\"null\" read=\"1\" status=\"-1\" locked=\"0\" date_sent=\"1767199999999\" sub_id=\"1\" />\r\n" +
                "</smses>\r\n"
        assertThat(text).isEqualTo(expected)
    }

    @Test
    fun illegalCharactersAreCleanedAndFileStaysReadable() {
        val nasty = "a\u0000b\u0001c\u001Fd\uD800e\uDC00f￾g￿h\u007Fi\u0085j\r\nk"
        val text = write(1) { it.writeSms(sms(nasty)) }
        assertThat(text).doesNotContain("\u0000")
        val back = SmsBackupXmlReader(text.byteInputStream()).records().first() as XmlSms
        // controls dropped, each unpaired surrogate becomes U+FFFD (neighbours kept); CRLF kept as two references
        assertThat(back.body).isEqualTo("abcd\uFFFDe\uFFFDfgh\u007Fi\u0085j\r\nk")
    }

    @Test
    fun placeholderCountIsRewrittenInAFile() {
        val f = File(tmp.root, "b.xml")
        FileOutputStream(f).use { out ->
            SmsBackupXmlWriter(out, "s", 1L, count = null, timeZone = utc).use { w ->
                repeat(7) { w.writeSms(sms("m$it", it)) }
            }
        }
        val reader = SmsBackupXmlReader(f.inputStream())
        val n = reader.records().count()
        assertThat(n).isEqualTo(7)
        assertThat(reader.header!!.count).isEqualTo(7)
        assertThat(f.readText()).contains("count=\"0000000007\"")
    }

    @Test(expected = IllegalStateException::class)
    fun unknownCountOnANonSeekableStreamIsRefused() {
        SmsBackupXmlWriter(ByteArrayOutputStream(), "s", 1L, count = null, timeZone = utc).use { it.writeSms(sms("x")) }
    }

    @Test
    fun announcedCountIsChecked() {
        // behaviour changed on purpose: a wrong count is an error in the result (close() throws it), not an ISE
        val e = runCatching { write(2) { it.writeSms(sms("x")) } }.exceptionOrNull()
        assertThat(e).isInstanceOf(BackupIncompleteException::class.java)
        assertThat((e as BackupIncompleteException).result.errors.single()).contains("announced")
    }

    @Test
    fun roundTripOfAwkwardTexts() {
        val bodies =
            listOf(
                "plain",
                "",
                "null",
                "سلام، خرید ۱۲۳۴ ریال ‌نیم‌فاصله",
                "emoji 😀👍🏽 family 👨‍👩‍👧",
                "line1\nline2\r\nline3\rline4\ttab",
                "quotes \" ' & < > &amp; &#10;",
                "  leading and trailing  ",
            )
        val text = write(bodies.size) { w -> bodies.forEachIndexed { i, b -> w.writeSms(sms(b, i)) } }
        val back = SmsBackupXmlReader(text.byteInputStream()).records().map { (it as XmlSms).body }.toList()
        // CR and LF inside a value survive as references (the writer escapes them), tabs too
        assertThat(back).containsExactlyElementsIn(bodies).inOrder()
    }

    @Test
    fun largeAttachmentStreamsBothWaysAndHashesMatch() {
        val payload = ByteArray(2 * 1024 * 1024).also { Random(42).nextBytes(it) }
        val expected = sha(payload.inputStream())
        val f = File(tmp.root, "mms.xml")
        FileOutputStream(f).use { out ->
            SmsBackupXmlWriter(out, "s", 1L, count = null, timeZone = utc).use { w ->
                w.writeMms(
                    XmlMms(
                        linkedMapOf("date" to "1767200100000", "msg_box" to "1", "address" to "+989000000001"),
                        listOf(
                            XmlPart(linkedMapOf("seq" to "0", "ct" to "text/plain", "text" to "hi")),
                            XmlPart(
                                linkedMapOf("seq" to "1", "ct" to "image/jpeg", "cl" to "x.jpg"),
                                dataSource = { payload.inputStream() },
                            ),
                        ),
                        listOf(XmlAddr("+989000000001", "137")),
                    ),
                )
            }
        }
        // read into memory (needs an explicit limit since the reader refuses large data without a sink: review M3)
        val mms1 = SmsBackupXmlReader(f.inputStream(), maxBufferedDataBytes = 4 * 1024 * 1024).records().first() as XmlMms
        assertThat(sha(mms1.parts[1].data!!.inputStream())).isEqualTo(expected)
        // read straight into a digest sink: never held as a whole
        val digest = MessageDigest.getInstance("SHA-256")
        var length = 0L
        val sink =
            object : OutputStream() {
                override fun write(b: Int) {
                    digest.update(b.toByte())
                    length++
                }

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    digest.update(b, off, len)
                    length += len
                }
            }
        val mms2 = SmsBackupXmlReader(f.inputStream()) { a -> if (a["ct"] == "image/jpeg") sink else null }.records().first() as XmlMms
        assertThat(mms2.parts[1].data).isNull()
        assertThat(length).isEqualTo(payload.size.toLong())
        assertThat(digest.digest().toList()).isEqualTo(expected.toList())
        // base64 is one unbroken string, data last
        assertThat(f.readText()).containsMatch("<part seq=\"1\" ct=\"image/jpeg\" cl=\"x.jpg\" data=\"[A-Za-z0-9+/=]{1000,}\" />")
    }

    @Test
    fun tenThousandMessagesRoundTripInConstantMemory() {
        val n = 10_000
        val f = File(tmp.root, "big.xml")
        val counter = Counting(FileOutputStream(f))
        SmsBackupXmlWriter(counter, "s", 1L, count = n, timeZone = utc).use { w ->
            for (i in 0 until n) w.writeSms(generated(i))
        }
        assertThat(counter.total).isGreaterThan(2_000_000L)
        // the writer never hands the sink more than a small, bounded chunk
        assertThat(counter.maxChunk).isAtMost(16 * 1024)

        val input = CountingIn(FileInputStream(f))
        val reader = SmsBackupXmlReader(input)
        var seen = 0
        var maxAhead = 0L
        for (r in reader.records()) {
            val s = r as XmlSms
            assertThat(s).isEqualTo(generated(seen))
            seen++
            // bytes the reader has pulled beyond what the records seen so far needed stay bounded
            maxAhead = maxOf(maxAhead, input.total - counter.total * seen / n)
        }
        assertThat(seen).isEqualTo(n)
        assertThat(reader.error).isNull()
        assertThat(reader.header!!.count).isEqualTo(n)
        assertThat(input.maxRequest).isAtMost(64 * 1024)
        assertThat(maxAhead).isLessThan(256 * 1024)
    }

    private fun generated(i: Int): XmlSms {
        val body =
            when (i % 4) {
                0 -> "سلام ریال ${i * 7}"
                1 -> "line one $i\nline two 😀"
                2 -> "A".repeat(100 + i % 300) + " & <$i>"
                else -> "short $i"
            }
        return sms(body, i)
    }

    private fun sha(input: InputStream): ByteArray {
        val d = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            d.update(buf, 0, r)
        }
        return d.digest()
    }

    private class Counting(
        private val inner: OutputStream,
    ) : OutputStream() {
        var total = 0L
        var maxChunk = 0

        override fun write(b: Int) {
            inner.write(b)
            total++
            maxChunk = maxOf(maxChunk, 1)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            inner.write(b, off, len)
            total += len
            maxChunk = maxOf(maxChunk, len)
        }

        override fun close() = inner.close()
    }

    private class CountingIn(
        private val inner: InputStream,
    ) : InputStream() {
        var total = 0L
        var maxRequest = 0

        override fun read(): Int = inner.read().also { if (it >= 0) total++ }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            maxRequest = maxOf(maxRequest, len)
            return inner.read(b, off, len).also { if (it > 0) total += it }
        }
    }
}
