package app.jubudu.data.backup.xml

import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BackupXmlMappingTest {
    private fun entity(
        outgoing: Boolean = false,
        delivery: DeliveryStatus? = null,
        body: String = "hello",
    ) = MessageEntity(
        threadId = 1,
        sender = "+989000000001",
        normalizedSender = "9000000001",
        body = body,
        timestamp = 1767200000000L,
        isRead = false,
        category = Category.PERSONAL,
        isOutgoing = outgoing,
        deliveryStatus = delivery,
        subscriptionId = 2,
        dateSent = 1767199990000L,
    )

    @Test
    fun incomingSms() {
        val x = BackupXmlMapping.toXmlSms(entity())
        assertThat(x.type).isEqualTo("1")
        assertThat(x.read).isEqualTo("0")
        assertThat(x.status).isEqualTo("-1")
        assertThat(x.dateSent).isEqualTo("1767199990000")
        assertThat(x.subId).isEqualTo("2")
        assertThat(x.attributes().map { it.first }).containsExactlyElementsIn(XmlSms.CORE_ATTRIBUTES).inOrder()
    }

    @Test
    fun outgoingStatuses() {
        assertThat(BackupXmlMapping.toXmlSms(entity(true, DeliveryStatus.DELIVERED)).status).isEqualTo("0")
        assertThat(BackupXmlMapping.toXmlSms(entity(true, DeliveryStatus.SENDING)).status).isEqualTo("32")
        val failed = BackupXmlMapping.toXmlSms(entity(true, DeliveryStatus.FAILED))
        assertThat(failed.status).isEqualTo("64")
        assertThat(failed.type).isEqualTo("5")
        val sent = BackupXmlMapping.toXmlSms(entity(true, DeliveryStatus.SENT))
        assertThat(sent.type).isEqualTo("2")
        assertThat(sent.read).isEqualTo("1")
        assertThat(sent.dateSent).isEqualTo("0")
    }

    @Test
    fun smsRoundTripThroughRestored() {
        val r = BackupXmlMapping.toRestored(BackupXmlMapping.toXmlSms(entity(body = "سلام")))
        assertThat(r.body).isEqualTo("سلام")
        assertThat(r.address).isEqualTo("+989000000001")
        assertThat(r.date).isEqualTo(1767200000000L)
        assertThat(r.dateSent).isEqualTo(1767199990000L)
        assertThat(r.box).isEqualTo(RestoredBox.INBOX)
        assertThat(r.read).isFalse()
        assertThat(r.subscriptionId).isEqualTo(2)
    }

    @Test
    fun mmsMapsToPartsAndAddresses() {
        val att = AttachmentEntity(messageId = 1, mimeType = "image/png", fileName = "p.png", sizeBytes = 3)
        val x = BackupXmlMapping.toXmlMms(entity(), listOf(BackupXmlMapping.AttachmentInput(att) { byteArrayOf(1, 2, 3).inputStream() }))
        assertThat(x["msg_box"]).isEqualTo("1")
        assertThat(x["date_sent"]).isEqualTo("1767199990")
        assertThat(x["text_only"]).isEqualTo("0")
        assertThat(x.parts.map { it["ct"] }).containsExactly("text/plain", "image/png").inOrder()
        assertThat(x.parts[1].dataSource).isNotNull()
        assertThat(x.addrs.first().type).isEqualTo("137")

        val sent = BackupXmlMapping.toXmlMms(entity(outgoing = true), emptyList())
        assertThat(sent["m_type"]).isEqualTo("128")
        assertThat(sent["text_only"]).isEqualTo("1")
        assertThat(sent.addrs.map { it.address }).containsExactly("insert-address-token", "+989000000001").inOrder()
    }
}
