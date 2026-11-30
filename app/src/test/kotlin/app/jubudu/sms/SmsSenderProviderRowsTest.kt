package app.jubudu.sms

import android.content.Context
import android.provider.Telephony
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import app.jubudu.testing.FakeSmsGateway
import app.jubudu.testing.RecordingSmsProvider
import app.jubudu.ui.common.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The delete guard and the phone's SMS store: a retry and a losing duplicate
 * schedule alarm must never delete from the store AND never leave a second
 * row of the same message in it - with the guard on or off.
 */
@RunWith(RobolectricTestRunner::class)
class SmsSenderProviderRowsTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private lateinit var dao: MessageDao
    private lateinit var sender: SmsSender
    private var keep = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RecordingSmsProvider.install(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.messageDao()
        val uiPrefs =
            UiPrefs(
                PreferenceDataStoreFactory.create {
                    File.createTempFile("ui_settings", ".preferences_pb")
                },
            )
        sender =
            SmsSender(
                context,
                dao,
                TelephonyWriter(context, ProviderDeleteGuard { keep }),
                uiPrefs,
                Dispatchers.IO,
                FakeSmsGateway(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun outgoing(
        status: DeliveryStatus,
        systemSmsId: Long? = null,
    ): Long =
        runBlocking {
            dao.insert(
                MessageEntity(
                    threadId = 1L,
                    sender = "+15551234567",
                    normalizedSender = "15551234567",
                    body = "hello there",
                    timestamp = 1_700_000_000_000L,
                    isRead = true,
                    category = Category.PERSONAL,
                    isOutgoing = true,
                    deliveryStatus = status,
                    systemSmsId = systemSmsId,
                ),
            )
        }

    private fun assertRetryReusesTheRow() =
        runBlocking<Unit> {
            RecordingSmsProvider.existingIds += 500L
            // markSent only touches the row while it is still this message (L2).
            RecordingSmsProvider.rows[500L] = "hello there" to 1_700_000_000_000L
            RecordingSmsProvider.addresses[500L] = "+15551234567"
            val id = outgoing(DeliveryStatus.FAILED, systemSmsId = 500L)

            sender.resend(id)

            assertThat(RecordingSmsProvider.deleted).isEmpty()
            assertThat(RecordingSmsProvider.inserts).isEmpty()
            val (uri, values) = RecordingSmsProvider.updates.single()
            assertThat(uri.toString()).isEqualTo("content://sms/500")
            assertThat(values.getAsInteger(Telephony.Sms.TYPE)).isEqualTo(Telephony.Sms.MESSAGE_TYPE_SENT)
            assertThat(dao.getById(id)?.systemSmsId).isEqualTo(500L)
            assertThat(dao.getById(id)?.deliveryStatus).isEqualTo(DeliveryStatus.SENDING)
        }

    @Test
    fun `guard on - a retry reuses the failed provider row, no delete and no second row`() {
        keep = true
        assertRetryReusesTheRow()
    }

    @Test
    fun `guard off - a retry reuses the failed provider row too`() {
        keep = false
        assertRetryReusesTheRow()
    }

    @Test
    fun `a retry whose provider row is gone writes one fresh row and repoints at it`() =
        runBlocking<Unit> {
            val id = outgoing(DeliveryStatus.FAILED, systemSmsId = 500L)

            sender.resend(id)

            assertThat(RecordingSmsProvider.deleted).isEmpty()
            assertThat(RecordingSmsProvider.inserts).hasSize(1)
            assertThat(dao.getById(id)?.systemSmsId).isEqualTo(900L)
        }

    private fun assertDuplicateAlarmWritesOneRow() =
        runBlocking<Unit> {
            val id = outgoing(DeliveryStatus.SCHEDULED)

            val first = sender.sendScheduled(id)
            val second = sender.sendScheduled(id)

            assertThat(first).isTrue()
            assertThat(second).isFalse()
            // The loser wrote nothing, so nothing was rolled back.
            assertThat(RecordingSmsProvider.deleted).isEmpty()
            assertThat(RecordingSmsProvider.inserts).hasSize(1)
            assertThat(dao.getById(id)?.systemSmsId).isEqualTo(900L)
        }

    @Test
    fun `guard on - a duplicate schedule alarm leaves exactly one provider row`() {
        keep = true
        assertDuplicateAlarmWritesOneRow()
    }

    @Test
    fun `guard off - a duplicate schedule alarm leaves exactly one provider row`() {
        keep = false
        assertDuplicateAlarmWritesOneRow()
    }
}
