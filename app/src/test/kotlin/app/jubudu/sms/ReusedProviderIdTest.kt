package app.jubudu.sms

import android.content.Context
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
 * Provider ids are reusable. L2: `markSent` only turns the provider row into a sent row while it
 * is still the same message. L3: writing a fresh provider id into Room releases another row's
 * stale claim instead of replacing (deleting) that row, and a scheduled send cannot stick.
 */
@RunWith(RobolectricTestRunner::class)
class ReusedProviderIdTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private lateinit var dao: MessageDao
    private lateinit var writer: TelephonyWriter
    private lateinit var sender: SmsSender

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
        val uiPrefs = UiPrefs(PreferenceDataStoreFactory.create { File.createTempFile("ui_settings", ".preferences_pb") })
        writer = TelephonyWriter(context, ProviderDeleteGuard { true })
        sender = SmsSender(context, dao, writer, uiPrefs, Dispatchers.IO, FakeSmsGateway())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(
        sender: String = "+15551234567",
        body: String = "hello there",
        timestamp: Long = 1_700_000_000_000L,
        status: DeliveryStatus? = null,
        systemSmsId: Long? = null,
        outgoing: Boolean = true,
    ): Long =
        runBlocking {
            dao.insert(
                MessageEntity(
                    threadId = 1L,
                    sender = sender,
                    normalizedSender = sender.removePrefix("+"),
                    body = body,
                    timestamp = timestamp,
                    isRead = true,
                    category = Category.PERSONAL,
                    isOutgoing = outgoing,
                    deliveryStatus = status,
                    systemSmsId = systemSmsId,
                ),
            )
        }

    private fun provider(
        id: Long,
        address: String,
        body: String,
        date: Long,
    ) {
        RecordingSmsProvider.existingIds += id
        RecordingSmsProvider.rows[id] = body to date
        RecordingSmsProvider.addresses[id] = address
    }

    // region L2

    @Test
    fun `L2 markSent updates the row when address, body and date still match`() {
        provider(500L, "+15551234567", "hello there", 1_700_000_000_000L)
        // An address spelled differently but normalising to the same recipient still matches.
        assertThat(writer.markSent(500L, "+1 555 123 4567", "hello there", 1_700_000_000_500L)).isNotNull()
        assertThat(RecordingSmsProvider.updates).hasSize(1)
    }

    @Test
    fun `L2 markSent leaves a row that now holds another body alone`() {
        provider(500L, "+15551234567", "a different message", 1_700_000_000_000L)
        assertThat(writer.markSent(500L, "+15551234567", "hello there", 1_700_000_000_000L)).isNull()
        assertThat(RecordingSmsProvider.updates).isEmpty()
    }

    @Test
    fun `L2 markSent leaves a row of another recipient alone`() {
        provider(500L, "+15559876543", "hello there", 1_700_000_000_000L)
        assertThat(writer.markSent(500L, "+15551234567", "hello there", 1_700_000_000_000L)).isNull()
        assertThat(RecordingSmsProvider.updates).isEmpty()
    }

    @Test
    fun `L2 markSent leaves a row outside the date window alone`() {
        provider(500L, "+15551234567", "hello there", 1_700_000_100_000L)
        assertThat(writer.markSent(500L, "+15551234567", "hello there", 1_700_000_000_000L)).isNull()
        assertThat(RecordingSmsProvider.updates).isEmpty()
    }

    @Test
    fun `L2 resend with a reused provider id writes a fresh row and never marks the other message`() =
        runBlocking<Unit> {
            provider(500L, "+15550000001", "someone else's text", 1_700_000_000_000L)
            val id = row(status = DeliveryStatus.FAILED, systemSmsId = 500L)

            sender.resend(id)

            assertThat(RecordingSmsProvider.updates).isEmpty()
            assertThat(RecordingSmsProvider.inserts).hasSize(1)
            assertThat(RecordingSmsProvider.deleted).isEmpty()
            assertThat(dao.getById(id)?.systemSmsId).isEqualTo(900L)
        }

    // endregion

    // region L3

    @Test
    fun `L3 sending onto a reused provider id releases the stale claim and deletes no row`() =
        runBlocking<Unit> {
            // A stale Room row still claims provider id 900, the id the next provider write gets.
            val stale = row(sender = "+15550000002", body = "old", systemSmsId = 900L, outgoing = false)

            val newId = sender.send("+15551234567", "fresh text")

            assertThat(dao.getById(stale)).isNotNull()
            assertThat(dao.getById(stale)?.systemSmsId).isNull()
            assertThat(dao.getById(newId)?.systemSmsId).isEqualTo(900L)
            assertThat(dao.getAll()).hasSize(2)
        }

    @Test
    fun `L3 a scheduled send onto a reused provider id is dispatched, not stuck in sending`() =
        runBlocking<Unit> {
            val stale = row(sender = "+15550000002", body = "old", systemSmsId = 900L, outgoing = false)
            val scheduled = row(status = DeliveryStatus.SCHEDULED)

            val dispatched = sender.sendScheduled(scheduled)

            assertThat(dispatched).isTrue()
            assertThat(dao.getById(scheduled)?.systemSmsId).isEqualTo(900L)
            assertThat(dao.getById(scheduled)?.deliveryStatus).isEqualTo(DeliveryStatus.SENDING)
            assertThat(dao.getById(stale)).isNotNull()
            assertThat(dao.getById(stale)?.systemSmsId).isNull()
        }

    @Test
    fun `L3 a retry onto a reused provider id releases the other claim`() =
        runBlocking<Unit> {
            val stale = row(sender = "+15550000002", body = "old", systemSmsId = 900L, outgoing = false)
            val failed = row(status = DeliveryStatus.FAILED, systemSmsId = 500L)

            sender.resend(failed)

            assertThat(dao.getById(failed)?.systemSmsId).isEqualTo(900L)
            assertThat(dao.getById(stale)?.systemSmsId).isNull()
        }

    // endregion
}
