package app.jubudu.data.backup.xml

import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.TimeZone

/** Tests for the review findings H1, H2, M1 to M6 and the low items of WO-m5-01. */
class BackupReviewFixesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val utc = TimeZone.getTimeZone("UTC")

    private fun sms(
        body: String,
        i: Int = 1,
    ) = XmlSms(address = "+98900000" + i.toString().padStart(4, '0'), date = (1767200000000L + i).toString(), body = body)

    private fun mms(
        vararg parts: XmlPart,
        date: String = "1767200100000",
    ) = XmlMms(
        linkedMapOf("date" to date, "msg_box" to "1", "address" to "+989000000001"),
        listOf(XmlPart(linkedMapOf("seq" to "0", "ct" to "text/plain", "text" to "hi"))) + parts,
        listOf(XmlAddr("+989000000001", "137")),
    )

    private fun part(
        seq: Int,
        source: () -> InputStream,
        expected: Long = -1,
    ) = XmlPart(linkedMapOf("seq" to "$seq", "ct" to "image/jpeg", "cl" to "p$seq.jpg"), dataSource = source, expectedSize = expected)

    private fun writerTo(out: ByteArrayOutputStream) = SmsBackupXmlWriter(out, "s", 1L, count = 3, timeZone = utc)

    private fun readAll(text: String): Pair<List<XmlRecord>, SmsBackupXmlReader> {
        val r = SmsBackupXmlReader(text.byteInputStream()) { null }
        return r.records().toList() to r
    }

    // ---- H1 -------------------------------------------------------------

    @Test
    fun unreadableAttachmentIsWrittenWithoutDataAndTheResultSaysSo() {
        val out = ByteArrayOutputStream()
        val w = writerTo(out)
        w.writeSms(sms("before"))
        w.writeMms(mms(part(1, { throw FileNotFoundException("gone") }), part(2, { byteArrayOf(1, 2, 3).inputStream() })))
        w.writeSms(sms("after", 2))
        val result = w.finish()
        assertThat(result.isComplete).isFalse()
        assertThat(result.skippedAttachments).isEqualTo(1)
        assertThat(result.writtenMessages).isEqualTo(3)
        assertThat(result.errors.single()).contains("p1.jpg")
        val (records, reader) = readAll(out.toString("UTF-8"))
        assertThat(reader.error).isNull()
        assertThat(records).hasSize(3)
        val m = records[1] as XmlMms
        assertThat(m.parts[1].hasData).isFalse()
        assertThat(m.parts[2].data).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat((records[2] as XmlSms).body).isEqualTo("after")
    }

    @Test
    fun failureOnTheFirstReadAlsoLeavesAnUnbrokenPart() {
        val out = ByteArrayOutputStream()
        val w = writerTo(out)
        w.writeMms(mms(part(1, { FailingIn(ByteArray(0), 0) })))
        val result = w.finish()
        assertThat(result.skippedAttachments).isEqualTo(1)
        assertThat(out.toString("UTF-8")).doesNotContain("data=\"\"")
        val (records, reader) = readAll(out.toString("UTF-8"))
        assertThat(reader.error).isNull()
        assertThat(records).hasSize(1)
    }

    @Test
    fun readFailureHalfWayKeepsAValidPrefixAndLaterRecords() {
        val out = ByteArrayOutputStream()
        val w = writerTo(out)
        w.writeMms(mms(part(1, { FailingIn(ByteArray(50_000) { 7 }, 50_000) })))
        w.writeSms(sms("after"))
        val result = w.finish()
        assertThat(result.isComplete).isFalse()
        assertThat(result.truncatedAttachments).isEqualTo(1)
        val (records, reader) = readAll(out.toString("UTF-8"))
        assertThat(reader.error).isNull()
        assertThat(records).hasSize(2)
        val len = (records[0] as XmlMms).parts[1].data!!.size
        assertThat(len).isGreaterThan(0)
        assertThat(len).isLessThan(50_000)
        assertThat(len % 3).isEqualTo(0)
        assertThat((records[1] as XmlSms).body).isEqualTo("after")
    }

    @Test
    fun closeCannotHideADamagedBackup() {
        val out = ByteArrayOutputStream()
        val e =
            runCatching {
                SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc).use { w ->
                    w.writeMms(mms(part(1, { throw FileNotFoundException() })))
                }
            }.exceptionOrNull()
        assertThat(e).isInstanceOf(BackupIncompleteException::class.java)
        assertThat((e as BackupIncompleteException).result.skippedAttachments).isEqualTo(1)
    }

    @Test
    fun finishThenCloseDoesNotThrowAgainAndResultIsStable() {
        val out = ByteArrayOutputStream()
        val w = SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc)
        w.writeMms(mms(part(1, { throw FileNotFoundException() })))
        val r1 = w.finish()
        w.close()
        assertThat(w.finish()).isSameInstanceAs(r1)
    }

    @Test
    fun sourceSizeDifferentFromAnnouncedIsReported() {
        val out = ByteArrayOutputStream()
        val w = SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc)
        w.writeMms(mms(part(1, { ByteArray(5).inputStream() }, expected = 10)))
        val r = w.finish()
        assertThat(r.truncatedAttachments).isEqualTo(1)
        assertThat(r.errors.single()).contains("expected 10")
    }

    @Test
    fun aSourceThatKeepsReturningZeroBytesDoesNotHang() {
        val stalled =
            object : InputStream() {
                override fun read() = 0

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) = 0
            }
        val out = ByteArrayOutputStream()
        val w = writerTo(out)
        w.writeMms(mms(part(1, { stalled })))
        assertThat(w.finish().skippedAttachments).isEqualTo(1)
    }

    @Test
    fun outputFailuresPropagateAndTheOutputIsStillClosed() {
        var closed = false
        val broken =
            object : OutputStream() {
                override fun write(b: Int): Unit = throw IOException("disk full")

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Unit = throw IOException("disk full")

                override fun close() {
                    closed = true
                }
            }
        val w = SmsBackupXmlWriter(broken, "s", 1L, count = 0, timeZone = utc)
        val e = runCatching { w.finish() }.exceptionOrNull()
        assertThat(e).isInstanceOf(IOException::class.java)
        assertThat(closed).isTrue()
    }

    @Test
    fun badAttributeNameIsRefusedBeforeAnythingOfTheRecordIsWritten() {
        val out = ByteArrayOutputStream()
        val w = writerTo(out)
        val bad = XmlMms(linkedMapOf("date" to "1", "bad name" to "x"))
        assertThat(runCatching { w.writeMms(bad) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        w.writeSms(sms("ok"))
        val text = out.toString("UTF-8")
        w.finish()
        assertThat(text).doesNotContain("<mms")
    }

    // ---- H2 -------------------------------------------------------------

    private fun entity(
        body: String = "hello",
        outgoing: Boolean = false,
        status: DeliveryStatus? = null,
        ts: Long = 1767200100000L,
        sender: String = "+989000000001",
    ) = MessageEntity(
        threadId = 1,
        sender = sender,
        normalizedSender = "9000000001",
        body = body,
        timestamp = ts,
        category = Category.PERSONAL,
        isOutgoing = outgoing,
        deliveryStatus = status,
    )

    private fun att(
        size: Long,
        name: String = "a.png",
    ) = BackupXmlMapping.AttachmentInput(AttachmentEntity(messageId = 1, mimeType = "image/png", fileName = name, sizeBytes = size)) {
        ByteArray(size.toInt()) { 1 }.inputStream()
    }

    @Test
    fun everyMmsGetsADeterministicIdAndSameSecondMmsAreNotDuplicates() {
        val a = BackupXmlMapping.toXmlMms(entity(body = "first photo"), listOf(att(3)))
        val b = BackupXmlMapping.toXmlMms(entity(body = "second photo"), listOf(att(4)))
        val again = BackupXmlMapping.toXmlMms(entity(body = "first photo"), listOf(att(3)))
        assertThat(a["m_id"]).startsWith("jubudu-")
        assertThat(a["m_id"]).isNotEqualTo(b["m_id"])
        assertThat(a["m_id"]).isEqualTo(again["m_id"])
        assertThat(a["tr_id"]).isEqualTo(a["m_id"]) // no transaction id known: the id stands in
        val sent = BackupXmlMapping.toXmlMms(entity(outgoing = true, status = DeliveryStatus.SENT), emptyList())
        assertThat(sent["m_id"]).startsWith("jubudu-")
        val withTr = BackupXmlMapping.toXmlMms(entity().copy(mmsTransactionId = "T1"), emptyList())
        assertThat(withTr["tr_id"]).isEqualTo("T1")

        // through a file, reader and the index used by restore
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 3, timeZone = utc).use {
            it.writeMms(a)
            it.writeMms(b)
            it.writeMms(again)
        }
        val (records, reader) = readAll(out.toString("UTF-8"))
        assertThat(reader.error).isNull()
        val index = MmsDuplicateIndex()
        val dup = records.map { index.checkAndAdd(BackupXmlMapping.toRestored(it)) }
        assertThat(dup).containsExactly(false, false, true).inOrder()
    }

    @Test
    fun idlessMmsWithDifferentContentAreNotDuplicatesWhenKeysAreGiven() {
        val m: (
            Long,
            String?,
            String?,
            Long,
            String?,
            String?,
            String?,
            String?,
        ) -> Boolean = { a, b, c, d, e, f, g, h -> DuplicateDetection.mmsMatches(a, b, c, d, e, f, g, h) }
        assertThat(m(10, null, null, 10, null, null, null, null)).isTrue() // the documented rule of the original
        assertThat(m(10, null, null, 10, null, null, "aaaa", "bbbb")).isFalse()
        assertThat(m(10, null, null, 10, null, null, "aaaa", "aaaa")).isTrue()
    }

    @Test
    fun mmsRoundTripEntityToXmlToRestoredWithPersianAndEmoji() {
        val body = "سلام 😀 عکس\nخط دوم & <ok>"
        val e =
            entity(
                body = body,
            ).copy(mmsRecipients = "[\"+989000000002\",\"+989000000003\"]", mmsContentLocation = "http://mmsc.example.com/x")
        val atts = listOf(att(2048, "عکس.png"))
        val x = BackupXmlMapping.toXmlMms(e, atts)
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc).use { it.writeMms(x) }
        val reader = SmsBackupXmlReader(out.toByteArray().inputStream()) { ByteArrayOutputStream() }
        val rec = reader.records().single()
        assertThat(reader.error).isNull()
        val r = BackupXmlMapping.toRestored(rec, reader.header)
        assertThat(r.isMms).isTrue()
        assertThat(r.body).isEqualTo(body)
        assertThat(r.addresses).containsExactly("+989000000001")
        assertThat(r.recipients).containsExactly("+989000000002", "+989000000003").inOrder()
        assertThat(r.parts.filter { it.dataLength >= 0 }.map { it.dataLength }).containsExactly(2048L)
        assertThat(r.parts.last().fileName).isEqualTo("عکس.png")
        assertThat(r.mmsMessageId).isEqualTo(BackupXmlMapping.mmsDeterministicId(e, atts))
        assertThat("jubudu-" + r.mmsContentKey).isEqualTo(r.mmsMessageId)
        assertThat(r.problems).isEmpty()
    }

    // ---- M1 -------------------------------------------------------------

    @Test
    fun scheduledMessagesAreNotWrittenAsSent() {
        val scheduled = entity(outgoing = true, status = DeliveryStatus.SCHEDULED)
        assertThat(BackupXmlMapping.isCarriedInXml(scheduled)).isFalse()
        assertThat(
            runCatching { BackupXmlMapping.toXmlSms(scheduled) }.exceptionOrNull(),
        ).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(
            runCatching {
                BackupXmlMapping.toXmlMms(scheduled, emptyList())
            }.exceptionOrNull(),
        ).isInstanceOf(IllegalArgumentException::class.java)
        val out = ByteArrayOutputStream()
        val w = SmsBackupXmlWriter(out, "s", 1L, count = 0, timeZone = utc)
        w.skipScheduled()
        val r = w.finish()
        assertThat(r.skippedScheduled).isEqualTo(1)
        assertThat(r.isComplete).isTrue()
        assertThat(BackupXmlMapping.toXmlSms(entity(outgoing = true, status = DeliveryStatus.SENDING)).type).isEqualTo("4")
        assertThat(
            BackupXmlMapping.toXmlMms(entity(outgoing = true, status = DeliveryStatus.SENDING), emptyList())["msg_box"],
        ).isEqualTo("4")
    }

    // ---- M2 -------------------------------------------------------------

    @Test
    fun sameCleaningOnBothSidesOfTheDuplicateComparison() {
        val onPhone = "page\u000Cbreak \uD83D half emoji"
        val inFile = "pagebreak � half emoji"
        assertThat(XmlText.sanitize(onPhone)).isEqualTo(inFile)
        assertThat(DuplicateDetection.smsMatches(1000, onPhone, "+989000000001", 1000, inFile, "+989000000001")).isTrue()
        assertThat(DuplicateDetection.bodyHash(onPhone)).isEqualTo(DuplicateDetection.bodyHash(inFile))
        val idx = SmsDuplicateIndex()
        idx.add(1000, onPhone, "+989000000001")
        assertThat(idx.isDuplicate(1000, inFile, "09000000001")).isTrue()
        val clean = "clean سلام 😀"
        assertThat(XmlText.sanitize(clean)).isSameInstanceAs(clean)
    }

    @Test
    fun sanitisedRecordsAreCounted() {
        val out = ByteArrayOutputStream()
        val w = SmsBackupXmlWriter(out, "s", 1L, count = 2, timeZone = utc)
        w.writeSms(sms("a\u0001b"))
        w.writeSms(sms("clean"))
        assertThat(w.finish().sanitisedRecords).isEqualTo(1)
    }

    // ---- M3, M5 ---------------------------------------------------------

    private fun bigFile(bytes: Int): String {
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 2, timeZone = utc).use {
            it.writeMms(mms(part(1, { ByteArray(bytes) { 5 }.inputStream() })))
            it.writeSms(sms("after"))
        }
        return out.toString("UTF-8")
    }

    @Test
    fun withoutASinkALargePartIsRefusedInsteadOfFillingTheHeap() {
        val reader = SmsBackupXmlReader(bigFile(300_000).byteInputStream())
        assertThat(reader.records().toList()).isEmpty()
        val e = reader.error as DataSinkRequiredException
        assertThat(e.partial!!.kind).isEqualTo("mms")
        assertThat(e.partial!!.partAttributes!!["cl"]).isEqualTo("p1.jpg")
        // a small part is fine without a sink, a bigger limit can be asked for
        assertThat(SmsBackupXmlReader(bigFile(1000).byteInputStream()).records().toList()).hasSize(2)
        assertThat(SmsBackupXmlReader(bigFile(300_000).byteInputStream(), maxBufferedDataBytes = 400_000).records().toList()).hasSize(2)
    }

    @Test
    fun withASinkTheLargePartStreams() {
        val sink = ByteArrayOutputStream()
        val reader = SmsBackupXmlReader(bigFile(300_000).byteInputStream()) { if (it["ct"] == "image/jpeg") sink else null }
        assertThat(reader.records().toList()).hasSize(2)
        assertThat(sink.size()).isEqualTo(300_000)
    }

    @Test
    fun aFileCutInsideDataClosesTheSinkAndNamesTheRecord() {
        val full = bigFile(100_000)
        val cut = full.substring(0, full.indexOf("data=\"") + 30_000)
        var closed = false
        var written = 0
        val aborted = ArrayList<Map<String, String>>()
        val sink =
            object : OutputStream() {
                override fun write(b: Int) {
                    written++
                }

                override fun close() {
                    closed = true
                }
            }
        val reader = SmsBackupXmlReader(cut.byteInputStream(), onAbortedData = { aborted += it }) { sink }
        assertThat(reader.records().toList()).isEmpty()
        assertThat(closed).isTrue()
        assertThat(written).isGreaterThan(0)
        assertThat(aborted).hasSize(1)
        assertThat(aborted[0]["cl"]).isEqualTo("p1.jpg")
        val e = reader.error as TruncatedBackupException
        assertThat(e.partial!!.kind).isEqualTo("mms")
        assertThat(e.partial!!.attributes["date"]).isEqualTo("1767200100000")
        assertThat(e.partial!!.partAttributes!!["ct"]).isEqualTo("image/jpeg")
        assertThat(e.partial!!.recordIndex).isEqualTo(0)
    }

    // ---- M4 -------------------------------------------------------------

    private fun countOf(text: String) = Regex("count=\"(\\d+)\"").find(text)!!.groupValues[1].toInt()

    @Test
    fun countRewriteUsesThePositionAtOpen() {
        val f = File(tmp.root, "pos.xml")
        FileOutputStream(f).use { out ->
            out.write("JUNK".toByteArray())
            val w = SmsBackupXmlWriter(out, "s", 1L, count = null, timeZone = utc)
            repeat(3) { w.writeSms(sms("m$it", it)) }
            assertThat(w.finish().isComplete).isTrue()
        }
        val text = f.readText()
        assertThat(text).startsWith("JUNK<?xml")
        val body = text.substring(4)
        assertThat(countOf(body)).isEqualTo(3)
        val reader = SmsBackupXmlReader(body.byteInputStream())
        assertThat(reader.records().count()).isEqualTo(3)
        assertThat(reader.error).isNull()
    }

    @Test
    fun appendModeNeverLeavesASilentlyWrongCount() {
        val f = File(tmp.root, "app.xml")
        f.writeText("JUNK")
        FileOutputStream(f, true).use { out ->
            val w = SmsBackupXmlWriter(out, "s", 1L, count = null, timeZone = utc)
            repeat(2) { w.writeSms(sms("m$it", it)) }
            val r = w.finish()
            // either the rewrite worked in place, or the result says it did not
            if (r.isComplete) assertThat(countOf(f.readText())).isEqualTo(2) else assertThat(r.errors.joinToString()).contains("append")
        }
    }

    @Test
    fun aPipeIsRefusedAtOpenSoTheCallerCanPassTheCount() {
        val fifo = File(tmp.root, "pipe")
        val ok = runCatching { ProcessBuilder("mkfifo", fifo.path).start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue(ok)
        val drain =
            Thread {
                FileInputStream(fifo).use { it.readBytes() }
            }
        drain.start()
        FileOutputStream(fifo).use { out ->
            val e = runCatching { SmsBackupXmlWriter(out, "s", 1L, count = null, timeZone = utc) }.exceptionOrNull()
            assertThat(e).isInstanceOf(IllegalStateException::class.java)
            // with the count given it works on the same pipe
            val w = SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc)
            w.writeSms(sms("x"))
            assertThat(w.finish().isComplete).isTrue()
        }
        drain.join(5000)
    }

    // ---- M6, L1 ---------------------------------------------------------

    @Test
    fun otherRootsAreExplicitErrors() {
        for (xml in listOf("<foo><sms body=\"a\"/></foo>", "<foo/>", "<?xml version='1.0'?><html><body/></html>")) {
            val r = SmsBackupXmlReader(xml.byteInputStream())
            assertThat(r.records().toList()).isEmpty()
            assertThat(r.error).isInstanceOf(InvalidBackupException::class.java)
            assertThat(r.header).isNull()
        }
        val calls = SmsBackupXmlReader("<?xml version='1.0'?><calls count='1'><call number='1' /></calls>".byteInputStream())
        calls.records().toList()
        assertThat(calls.error!!.message).contains("call-log")
        // an empty but valid backup is not an error
        val empty = SmsBackupXmlReader("<smses count=\"0\"/>".byteInputStream())
        assertThat(empty.records().toList()).isEmpty()
        assertThat(empty.error).isNull()
    }

    @Test
    fun doctypeWithBracketInsideQuotesAndBillionLaughsStayHarmless() {
        val xml =
            "<?xml version='1.0'?><!DOCTYPE smses [ <!ENTITY a \"x]y\"> <!ENTITY lol \"lol\"> <!ENTITY lol2 \"&lol;&lol;\"> ]>" +
                "<smses count='1'><sms body='&lol2; &a;' address='b' /></smses>"
        val r = SmsBackupXmlReader(xml.byteInputStream())
        val rec = r.records().toList()
        assertThat(r.error).isNull()
        assertThat((rec.single() as XmlSms).body).isEqualTo("&lol2; &a;")
    }

    @Test
    fun utf16AndInvalidUtf8AreRejectedClearly() {
        val xml = "<smses count=\"1\"><sms body=\"a\" address=\"b\" /></smses>"
        for (bytes in listOf(xml.toByteArray(Charsets.UTF_16LE), xml.toByteArray(Charsets.UTF_16BE), xml.toByteArray(Charsets.UTF_16))) {
            val r = SmsBackupXmlReader(ByteArrayInputStream(bytes))
            assertThat(r.records().toList()).isEmpty()
            assertThat(r.error).isInstanceOf(InvalidBackupException::class.java)
            assertThat(r.error!!.message).contains("UTF-16")
        }
        val bad = "<smses><sms body=\"a".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28) + "\" address=\"b\" /></smses>".toByteArray()
        val r = SmsBackupXmlReader(ByteArrayInputStream(bad))
        r.records().toList()
        assertThat(r.error).isInstanceOf(InvalidBackupException::class.java)
    }

    @Test
    fun oneByteAtATimeGivesTheSameRecords() {
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 60, timeZone = utc).use { w ->
            for (i in 0 until 60) w.writeSms(sms("سلام 😀 $i & \"q\" \n ${"x".repeat(i * 3)}", i))
        }
        val bytes = out.toByteArray()
        val trickle =
            object : InputStream() {
                var p = 0

                override fun read(): Int = if (p < bytes.size) bytes[p++].toInt() and 0xFF else -1

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (len == 0) return 0
                    val c = read()
                    if (c < 0) return -1
                    b[off] = c.toByte()
                    return 1
                }
            }
        val a = SmsBackupXmlReader(trickle).records().toList()
        val b = SmsBackupXmlReader(ByteArrayInputStream(bytes)).records().toList()
        assertThat(a).hasSize(60)
        assertThat(a).isEqualTo(b)
    }

    // ---- low items --------------------------------------------------------

    @Test
    fun aRealBodyNullSurvivesInOwnFilesAndReadsEmptyInForeignOnes() {
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc).use { it.writeSms(sms("null")) }
        val reader = SmsBackupXmlReader(out.toByteArray().inputStream())
        val rec = reader.records().single()
        assertThat(reader.header!!.jubuduFormat).isEqualTo(1)
        assertThat(BackupXmlMapping.toRestored(rec, reader.header).body).isEqualTo("null")
        assertThat(BackupXmlMapping.toRestored(rec).body).isEqualTo("") // legacy rule, no marker
    }

    @Test
    fun missingDateIsAProblemAndMissingReadMeansRead() {
        val r = BackupXmlMapping.toRestored(XmlSms(address = "a", body = "x")) // date and read are the literal null
        assertThat(r.problems).isNotEmpty()
        assertThat(r.read).isTrue()
        assertThat(BackupXmlMapping.toRestored(XmlSms(address = "a", date = "5", read = "0")).read).isFalse()
        assertThat(BackupXmlMapping.toRestored(XmlSms(address = "a", date = "5")).problems).isEmpty()
    }

    @Test
    fun callingCodeTableKeepsDifferentNumbersApart() {
        val m = DuplicateDetection::addressesMatch
        assertThat(m("+12025550123", "2025550123")).isTrue()
        assertThat(m("+12025550123", "02025550123")).isTrue()
        assertThat(m("+12025550123", "25550123")).isFalse()
        assertThat(m("+12025550123", "025550123")).isFalse()
        assertThat(m("+989000000001", "09000000001")).isTrue()
        assertThat(DuplicateDetection.callingCodeLength("989000000001")).isEqualTo(2)
        assertThat(DuplicateDetection.callingCodeLength("12025550123")).isEqualTo(1)
        assertThat(DuplicateDetection.callingCodeLength("971500000000")).isEqualTo(3)
    }

    @Test
    fun unknownSmsAttributesAreKeptAndWrittenBack() {
        val xml = "<smses count='1'><sms address='a' date='1' body='b' s_chat='1' custom='x&amp;y' /></smses>"
        val sms = SmsBackupXmlReader(xml.byteInputStream()).records().single() as XmlSms
        assertThat(sms.extraAttributes).containsExactly("s_chat", "1", "custom", "x&y")
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc).use { it.writeSms(sms) }
        val back = SmsBackupXmlReader(out.toByteArray().inputStream()).records().single() as XmlSms
        assertThat(back.extraAttributes).isEqualTo(sms.extraAttributes)
    }

    @Test
    fun groupSentMmsWritesAllRecipientsInTheAddress() {
        val e = entity(outgoing = true, status = DeliveryStatus.SENT).copy(mmsRecipients = "[\"+989000000002\",\"+989000000003\"]")
        val x = BackupXmlMapping.toXmlMms(e, emptyList())
        assertThat(x["address"]).isEqualTo("+989000000002~+989000000003")
        assertThat(BackupXmlMapping.toRestored(x).addresses).containsExactly("+989000000002", "+989000000003").inOrder()
    }

    private class FailingIn(
        private val data: ByteArray,
        private val failAt: Int,
    ) : InputStream() {
        private var p = 0

        override fun read(): Int {
            if (p >= failAt) throw IOException("read error")
            return if (p < data.size) data[p++].toInt() and 0xFF else -1
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (p >= failAt) throw IOException("read error")
            if (p >= data.size) return -1
            val n = minOf(len, data.size - p, failAt - p)
            System.arraycopy(data, p, b, off, n)
            p += n
            return n
        }
    }
}
