package app.jubudu.data.backup.xml

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SmsBackupXmlReaderTest {
    private fun golden() = javaClass.getResourceAsStream("/backupxml/golden-original-style.xml")!!

    @Test
    fun readsOriginalStyleFile() {
        val reader = SmsBackupXmlReader(golden())
        val records = reader.records().toList()
        val header = reader.header!!
        assertThat(header.count).isEqualTo(5)
        assertThat(header.backupSet).isEqualTo("set-0001")
        assertThat(header.backupDate).isEqualTo(1767261600000L)
        assertThat(header.type).isEqualTo("full")
        assertThat(reader.error).isNull()
        assertThat(records).hasSize(5)

        val first = records[0] as XmlSms
        assertThat(first.body).isEqualTo("line one\nline two 😀 & <tag> \"q\"")
        assertThat(first.address).isEqualTo("+989000000001")
        assertThat(first.subId).isEqualTo("1")
        assertThat(first.readableDate).isEqualTo("x")
        assertThat(first.contactName).isEqualTo("(Unknown)")

        val second = records[1] as XmlSms
        // Persian, a hex reference and a legacy surrogate-pair reference pair
        assertThat(second.body).isEqualTo("سلام 😀 😀")
        assertThat(second.serviceCenter).isEqualTo("+989000000099")
        assertThat(second.locked).isEqualTo("1")

        val draft = records[2] as XmlSms
        assertThat(draft.body).isEqualTo(XML_NULL)
        assertThat(draft.type).isEqualTo("3")

        val mms = records[3] as XmlMms
        assertThat(mms["msg_box"]).isEqualTo("1")
        assertThat(mms.parts).hasSize(3)
        assertThat(mms.parts[0]["text"]).isEqualTo("hello")
        assertThat(mms.parts[0].hasData).isFalse()
        assertThat(String(mms.parts[1].data!!)).isEqualTo("hello")
        assertThat(mms.parts[2].hasData).isTrue()
        assertThat(mms.parts[2].data).isEmpty()
        assertThat(mms.addrs.map { it.type }).containsExactly("137", "151").inOrder()

        val last = records[4] as XmlSms
        assertThat(last.body).isEqualTo("tab\there")
    }

    @Test
    fun tabReferenceIsKeptAsTab() {
        val xml = "<smses><sms body=\"a&#9;b\" /></smses>"
        val sms = SmsBackupXmlReader(xml.byteInputStream()).records().first() as XmlSms
        assertThat(sms.body).isEqualTo("a\tb")
    }

    @Test
    fun mappingOfGoldenRecords() {
        val records = SmsBackupXmlReader(golden()).records().toList()
        val sms = BackupXmlMapping.toRestored(records[0])
        assertThat(sms.box).isEqualTo(RestoredBox.INBOX)
        assertThat(sms.dateSent).isEqualTo(1767199998000L)
        assertThat(sms.subscriptionId).isEqualTo(1)
        val sent = BackupXmlMapping.toRestored(records[1])
        assertThat(sent.box).isEqualTo(RestoredBox.SENT)
        assertThat(sent.dateSent).isNull()
        assertThat(sent.subscriptionId).isNull()
        assertThat(sent.protocol).isNull()
        assertThat(BackupXmlMapping.toRestored(records[2]).box).isEqualTo(RestoredBox.DRAFT)
        val mms = BackupXmlMapping.toRestored(records[3])
        assertThat(mms.isMms).isTrue()
        assertThat(mms.date).isEqualTo(1767200100000L)
        assertThat(mms.dateSent).isEqualTo(1767200099000L)
        assertThat(mms.body).isEqualTo("hello")
        assertThat(mms.addresses).containsExactly("+989000000001")
        assertThat(mms.mmsTransactionId).isEqualTo("proto:abc")
        assertThat(mms.mmsMessageId).isNull()
    }

    @Test
    fun outboxFailedQueuedNeverStayUnsent() {
        for (t in listOf("2", "4", "5", "6")) {
            val r = BackupXmlMapping.toRestored(XmlSms(address = "+989000000001", date = "1", type = t, body = "x"))
            assertThat(r.box).isEqualTo(RestoredBox.SENT)
        }
    }

    @Test
    fun mmsDateInSecondsIsAccepted() {
        val mms = XmlMms(linkedMapOf("date" to "1767200100", "msg_box" to "2", "address" to "+989000000001"))
        assertThat(BackupXmlMapping.toRestored(mms).date).isEqualTo(1767200100000L)
    }

    @Test
    fun truncatedFileYieldsCompleteRecordsThenReportsError() {
        val full = golden().readBytes().toString(Charsets.UTF_8)
        // cut in the middle of the second part's data attribute
        val cut = full.substring(0, full.indexOf("aGVsbG8=") + 3)
        val reader = SmsBackupXmlReader(cut.byteInputStream())
        val records = reader.records().toList()
        assertThat(records).hasSize(3) // three sms; the mms was cut
        assertThat(reader.error).isInstanceOf(TruncatedBackupException::class.java)
    }

    @Test
    fun missingRootEndIsReportedAfterAllRecords() {
        val xml = "<smses count=\"1\"><sms body=\"a\" address=\"b\" />\n"
        val reader = SmsBackupXmlReader(xml.byteInputStream())
        assertThat(reader.records().toList()).hasSize(1)
        assertThat(reader.error).isInstanceOf(TruncatedBackupException::class.java)
    }

    @Test
    fun emptyAndGarbageInputDoNotThrow() {
        for (s in listOf("", "not xml at all", "<?xml version='1.0'?>")) {
            val reader = SmsBackupXmlReader(s.byteInputStream())
            assertThat(reader.records().toList()).isEmpty()
            assertThat(reader.error).isNotNull()
        }
    }

    @Test
    fun malformedReferencesAreKeptAsText() {
        val xml = "<smses><sms body=\"a &amp b &#xZZ; &#99999999; &nope; c &\" /></smses>"
        val sms = SmsBackupXmlReader(xml.byteInputStream()).records().first() as XmlSms
        assertThat(sms.body).isEqualTo("a &amp b &#xZZ; &#99999999; &nope; c &")
    }

    @Test
    fun singleQuotedAttributesAndBomAreAccepted() {
        val xml = "﻿<smses count='1'><sms body='it&apos;s \"ok\"' address='+989000000001'/></smses>"
        val sms = SmsBackupXmlReader(xml.byteInputStream()).records().first() as XmlSms
        assertThat(sms.body).isEqualTo("it's \"ok\"")
    }

    @Test
    fun partDataCanGoToASinkWithoutBeingBuffered() {
        val sunk = java.io.ByteArrayOutputStream()
        val reader = SmsBackupXmlReader(golden()) { attrs -> if (attrs["ct"] == "image/jpeg") sunk else null }
        val mms = reader.records().filterIsInstance<XmlMms>().first()
        assertThat(mms.parts[1].data).isNull()
        assertThat(mms.parts[1].dataLength).isEqualTo(5L)
        assertThat(String(sunk.toByteArray())).isEqualTo("hello")
    }
}
