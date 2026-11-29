package app.jubudu.data.backup.xml

import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.db.MmsStatus
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.TimeZone

class JubuduBackupExtrasTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun entity(
        body: String = "رمز یکبار مصرف 12345",
        ts: Long = 1767200000123L,
        sender: String = "+989000000001",
    ) = MessageEntity(
        threadId = 1,
        sender = sender,
        normalizedSender = "9000000001",
        body = body,
        timestamp = ts,
        category = Category.OTP,
        subCategory = SubCategory.OTP,
        isArchived = true,
        isBlockedSender = true,
        deletedAt = 1767300000000L,
        providerDeletePending = true,
        subscriptionId = 2,
        sendFailureReason = "NO_SERVICE",
        deliveredAt = 1767200005000L,
    )

    private fun roundTrip(entries: List<MessageExtras>): Pair<List<MessageExtras>, JubuduExtrasReader> {
        val out = ByteArrayOutputStream()
        JubuduExtrasWriter(out, "set-0001").use { w -> entries.forEach { w.write(it) } }
        val r = JubuduExtrasReader(ByteArrayInputStream(out.toByteArray()))
        return r.entries().toList() to r
    }

    @Test
    fun everyCarriedFieldRoundTripsThroughJsonLines() {
        val e =
            ExtrasBuilder
                .forMessage(
                    entity(),
                    userCategory = "IMPORTANT",
                )!!
                .copy(mmsStatus = MmsStatus.FAILED.name, mmsContentLocation = "http://mmsc.example.com/m1")
        assertThat(e.category).isEqualTo("OTP")
        assertThat(e.archived).isTrue()
        assertThat(e.blocked).isTrue()
        assertThat(e.deletedAt).isEqualTo(1767300000000L)
        val (back, reader) = roundTrip(listOf(e))
        assertThat(back).containsExactly(e)
        assertThat(reader.backupSet).isEqualTo("set-0001")
        assertThat(reader.problems).isEmpty()
    }

    @Test
    fun oneLinePerEntryEvenWithNewlinesAndEmptyEntriesAreSkipped() {
        val out = ByteArrayOutputStream()
        val w = JubuduExtrasWriter(out)
        val sched =
            MessageExtras(
                key = "x:1:2:3",
                scheduled = ScheduledExtra(sender = "+989000000001", body = "line1\nline2\r\n😀", timestamp = 5, scheduledAt = 6),
            )
        assertThat(w.write(sched)).isTrue()
        assertThat(w.write(MessageExtras(key = "s:1:a:b"))).isFalse()
        w.close()
        val lines = out.toString("UTF-8").trimEnd('\n').split('\n')
        assertThat(lines).hasSize(2) // header + entry
        assertThat(w.written).isEqualTo(1)
    }

    @Test
    fun smsKeyIsTheSameForTheMessageAndItsRestoredCopy() {
        val e = entity()
        val x = BackupXmlMapping.toXmlSms(e)
        val restored = BackupXmlMapping.toRestored(x)
        val key = ExtrasBuilder.forMessage(e)!!.key
        assertThat(ExtrasKey.of(restored)).isEqualTo(key)
        // the phone number may come back in another written form
        assertThat(ExtrasKey.forSms(e.timestamp, "09000000001", e.body)).isEqualTo(key)
        assertThat(ExtrasKey.forSms(e.timestamp + 1, e.sender, e.body)).isNotEqualTo(key)
        assertThat(ExtrasKey.forSms(e.timestamp, e.sender, e.body + "x")).isNotEqualTo(key)
    }

    @Test
    fun extrasAreReattachedToRestoredMessagesByContentKey() {
        val a = entity("پیام اول", 1767200000100L)
        val b = entity("پیام دوم", 1767200000100L)
        val c =
            entity(
                "بدون اطلاعات",
                1767200000300L,
            ).copy(
                category = Category.UNKNOWN,
                subCategory = null,
                isArchived = false,
                isBlockedSender = false,
                deletedAt = null,
                providerDeletePending = false,
                subscriptionId = null,
                sendFailureReason = null,
                deliveredAt = null,
            )
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 3, timeZone = utc).use { w ->
            listOf(a, b, c).forEach { w.writeSms(BackupXmlMapping.toXmlSms(it)) }
        }
        val extras = listOf(a, b, c).mapNotNull { ExtrasBuilder.forMessage(it, userCategory = if (it === b) "PERSONAL" else null) }
        val (entries, reader) = roundTrip(extras)
        assertThat(reader.problems).isEmpty()
        val index = ExtrasIndex(entries.asSequence())
        val xmlReader = SmsBackupXmlReader(out.toByteArray().inputStream())
        val restored = xmlReader.records().map { BackupXmlMapping.toRestored(it, xmlReader.header) }
        val joined = index.attachAll(restored).toList()
        assertThat(joined).hasSize(3)
        assertThat(joined[0].extras!!.deletedAt).isEqualTo(1767300000000L)
        assertThat(joined[0].extras!!.userCategory).isNull()
        assertThat(joined[1].extras!!.userCategory).isEqualTo("PERSONAL")
        assertThat(joined[1].extras!!.category).isEqualTo("OTP")
        // c still carries its category name (UNKNOWN), a missing entry would be null
        assertThat(joined[2].extras!!.category).isEqualTo("UNKNOWN")
        assertThat(index.unclaimed(joined.mapNotNull { it.extras?.key }.toSet())).isEmpty()
    }

    @Test
    fun mmsExtrasAreKeyedByTheDeterministicMessageId() {
        val e =
            entity(
                "عکس 😀",
            ).copy(mmsStatus = MmsStatus.FAILED, mmsContentLocation = "http://mmsc.example.com/m2", mmsTransactionId = "T9")
        val atts = listOf(AttachmentEntity(messageId = 1, mimeType = "image/png", fileName = "a.png", sizeBytes = 10))
        val extras = ExtrasBuilder.forMessage(e, atts, isMms = true)!!
        assertThat(extras.key).isEqualTo(
            "m:" +
                BackupXmlMapping.mmsDeterministicId(
                    e,
                    atts.map {
                        BackupXmlMapping.AttachmentInput(it) { ByteArray(10).inputStream() }
                    },
                ),
        )
        assertThat(extras.mmsStatus).isEqualTo("FAILED")
        assertThat(extras.mmsContentLocation).isEqualTo("http://mmsc.example.com/m2")

        val x = BackupXmlMapping.toXmlMms(e, atts.map { BackupXmlMapping.AttachmentInput(it) { ByteArray(10).inputStream() } })
        val out = ByteArrayOutputStream()
        SmsBackupXmlWriter(out, "s", 1L, count = 1, timeZone = utc).use { it.writeMms(x) }
        val reader = SmsBackupXmlReader(out.toByteArray().inputStream()) { ByteArrayOutputStream() }
        val restored = BackupXmlMapping.toRestored(reader.records().single(), reader.header)
        assertThat(ExtrasIndex(sequenceOf(extras)).attach(restored)).isEqualTo(extras)
    }

    @Test
    fun scheduledMessagesAreCarriedInFullAndNotAttachedToAnyMessage() {
        val s =
            entity("یادآوری فردا").copy(
                isOutgoing = true,
                deliveryStatus = DeliveryStatus.SCHEDULED,
                scheduledAt = 1767500000000L,
                timestamp = 1767500000000L,
                subscriptionId = 1,
            )
        val x = ExtrasBuilder.forMessage(s)!!
        assertThat(x.scheduled!!.body).isEqualTo("یادآوری فردا")
        assertThat(x.scheduled!!.scheduledAt).isEqualTo(1767500000000L)
        assertThat(x.scheduled!!.subscriptionId).isEqualTo(1)
        val (back, _) = roundTrip(listOf(x))
        val index = ExtrasIndex(back.asSequence())
        assertThat(index.scheduled).containsExactly(x)
        assertThat(index.size).isEqualTo(0)
    }

    @Test
    fun readerIsLenientAboutBadLinesUnknownFieldsAndACutLastLine() {
        val text =
            "{\"format\":\"jubudu-extras\",\"version\":2,\"backupSet\":\"s\"}\n" +
                "{\"key\":\"s:1:a:b\",\"category\":\"OTP\",\"somethingNew\":[1,2]}\n" +
                "not json at all\n" +
                "{\"nokey\":true}\n" +
                "\n" +
                "{\"key\":\"s:2:a:b\",\"archived\":tr" // cut
        val r = JubuduExtrasReader(text.byteInputStream())
        val entries = r.entries().toList()
        assertThat(entries.map { it.key }).containsExactly("s:1:a:b")
        assertThat(entries[0].category).isEqualTo("OTP")
        assertThat(r.problems).hasSize(4) // newer version, bad line, no key, cut line
    }

    @Test
    fun aFileWithoutAHeaderStillReads() {
        val r = JubuduExtrasReader("{\"key\":\"s:1:a:b\",\"blocked\":true}\n".byteInputStream())
        assertThat(r.entries().single().blocked).isTrue()
        assertThat(r.problems).isEmpty()
    }
}
