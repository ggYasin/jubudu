package app.jubudu.work

import android.app.NotificationManager
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageDao
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.DelayedSendDelay
import app.jubudu.mms.SendFailureReason
import app.jubudu.notification.MessageNotifier
import app.jubudu.notification.MutedSenderGate
import app.jubudu.notification.NotificationSectionGate
import app.jubudu.notification.NotificationSenderResolver
import app.jubudu.notification.SenderIconFactory
import app.jubudu.sms.ContactsSource
import app.jubudu.sms.PendingSend
import app.jubudu.sms.SmsSender
import app.jubudu.sms.TelephonyWriter
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.FakeSmsGateway
import app.jubudu.ui.common.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * F20 review fixes: a pending send is marked explicitly (M1), a late one is
 * never sent hours after the fact (M2), and the queue keeps its order (L2).
 */
@RunWith(RobolectricTestRunner::class)
class DelayedSendMarkerRecoveryTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private lateinit var dao: MessageDao
    private lateinit var scheduler: MessageScheduler
    private lateinit var smsSender: SmsSender
    private lateinit var gateway: FakeSmsGateway
    private lateinit var recovery: ScheduledSendRecovery

    private val now = System.currentTimeMillis()
    private val phone = "+15551234567"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.messageDao()
        val uiPrefs = UiPrefs(PreferenceDataStoreFactory.create { File.createTempFile("ui_settings", ".preferences_pb") })
        gateway = FakeSmsGateway()
        smsSender = SmsSender(context, dao, TelephonyWriter(context), uiPrefs, Dispatchers.Unconfined, gateway)
        scheduler = MessageScheduler(dao, smsSender, ScheduledSendAlarms(context), uiPrefs, Dispatchers.Unconfined)
        val settings = FakeSettingsRepository()
        val notifier =
            MessageNotifier(
                context,
                NotificationSenderResolver(context, ContactsSource(context), SenderIdLookup { null }),
                SenderIconFactory(context),
                NotificationSectionGate(settings),
                MutedSenderGate(settings),
            )
        recovery = ScheduledSendRecovery(scheduler, notifier, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
    }

    @After
    fun tearDown() {
        db.close()
    }

    // --- M1: the marker, not the clock ---------------------------------

    @Test
    fun `a delayed send is marked when created and the marker is cleared when it is sent`() =
        runBlocking<Unit> {
            val id = scheduler.schedule(phone, "hi", null, now + 5_000L, delayedSend = true)
            assertThat(PendingSend.isPending(dao.getById(id))).isTrue()

            smsSender.sendScheduled(id)

            val sent = dao.getById(id)!!
            assertThat(sent.matchedRuleId).isNull()
            assertThat(PendingSend.isPending(sent)).isFalse()
        }

    @Test
    fun `the marker is gone with a cancelled row`() =
        runBlocking<Unit> {
            val id = scheduler.schedule(phone, "hi", null, now + 5_000L, delayedSend = true)
            assertThat(scheduler.cancelDelayed(id)).isEqualTo("hi")
            assertThat(dao.getById(id)).isNull()
        }

    @Test
    fun `a message scheduled a few seconds ahead, or overdue, is not a pending send`() =
        runBlocking<Unit> {
            val soon = scheduler.schedule(phone, "in 20 seconds", null, now + 20_000L)
            val overdue = scheduler.schedule(phone, "overdue", null, now - 5_000L)
            assertThat(PendingSend.isPending(dao.getById(soon))).isFalse()
            assertThat(PendingSend.isPending(dao.getById(overdue))).isFalse()
            assertThat(dao.getById(soon)!!.matchedRuleId).isNull()
        }

    @Test
    fun `a clock set back keeps a pending send pending and short, not hours late`() =
        runBlocking<Unit> {
            val delayed = scheduler.schedule(phone, "undo me", null, now + 3_600_000L, delayedSend = true)
            val planned = scheduler.schedule(phone, "planned", null, now + 3_600_000L)

            scheduler.rearmAll(nowMs = now)

            val row = dao.getById(delayed)!!
            assertThat(PendingSend.isPending(row)).isTrue()
            assertThat(row.scheduledAt!!).isAtMost(now + DelayedSendDelay.entries.maxOf { it.millis })
            assertThat(dao.getById(planned)!!.scheduledAt).isEqualTo(now + 3_600_000L)
            assertThat(gateway.sends).isEmpty()
        }

    // --- M2: lateness bound ---------------------------------------------

    @Test
    fun `an overdue pending send within the grace period is sent`() =
        runBlocking<Unit> {
            scheduler.schedule(phone, "on time enough", null, now - 60_000L, delayedSend = true)

            val tooLate = scheduler.rearmAll(nowMs = now)

            assertThat(tooLate).isEmpty()
            assertThat(gateway.sends.map { it.parts }).containsExactly(listOf("on time enough"))
        }

    @Test
    fun `an overdue pending send past the grace period is not sent but fails with the reason and keeps its text`() =
        runBlocking<Unit> {
            val id = scheduler.schedule(phone, "much too late", null, now - PendingSend.GRACE_MS - 1_000L, delayedSend = true)

            val tooLate = scheduler.rearmAll(nowMs = now)

            assertThat(tooLate.map { it.id }).containsExactly(id)
            assertThat(gateway.sends).isEmpty()
            val row = dao.getById(id)!!
            assertThat(row.deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
            assertThat(row.sendFailureReason).isEqualTo(SendFailureReason.APP_STOPPED.name)
            assertThat(row.body).isEqualTo("much too late")
            assertThat(PendingSend.isPending(row)).isFalse()
            // The existing Retry flow works on it.
            smsSender.resend(id)
            assertThat(gateway.sends.map { it.parts }).containsExactly(listOf("much too late"))
        }

    @Test
    fun `an overdue PLANNED schedule more than an hour late is not sent (A7)`() =
        runBlocking<Unit> {
            val id = scheduler.schedule(phone, "planned for the morning", null, now - 8 * 3_600_000L)

            assertThat(scheduler.rearmAll(nowMs = now).map { it.id }).containsExactly(id)

            assertThat(gateway.sends).isEmpty()
            assertThat(dao.getById(id)!!.deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
        }

    @Test
    fun `an overdue PLANNED schedule within the hour still fires`() =
        runBlocking<Unit> {
            scheduler.schedule(phone, "planned a bit ago", null, now - 30 * 60_000L)

            assertThat(scheduler.rearmAll(nowMs = now)).isEmpty()

            assertThat(gateway.sends.map { it.parts }).containsExactly(listOf("planned a bit ago"))
        }

    @Test
    fun `force-stop then app start - recovery sends the one in grace, fails the late one and notifies once`() =
        runBlocking<Unit> {
            // A force-stop cleared the alarms and no boot followed: only rows remain in Room.
            scheduler.schedule(phone, "within grace", null, now - 30_000L, delayedSend = true)
            val late = scheduler.schedule("+15557654321", "stale", null, now - 600_000L, delayedSend = true)

            recovery.recover(nowMs = now)

            assertThat(gateway.sends.map { it.parts }).containsExactly(listOf("within grace"))
            assertThat(dao.getById(late)!!.deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
            val manager = context.getSystemService(NotificationManager::class.java)
            assertThat(shadowOf(manager).allNotifications).hasSize(1)

            // A second app start finds nothing left to do.
            recovery.recover(nowMs = now)
            assertThat(gateway.sends).hasSize(1)
            assertThat(shadowOf(manager).allNotifications).hasSize(1)
        }

    // --- L2: queue order --------------------------------------------------

    @Test
    fun `Send now on a later message sends the earlier pending one first`() =
        runBlocking<Unit> {
            scheduler.schedule(phone, "first", null, now + 5_000L, delayedSend = true)
            val second = scheduler.schedule(phone, "second", null, now + 5_001L, delayedSend = true)

            scheduler.sendNow(second)

            assertThat(gateway.sends.map { it.parts.single() }).containsExactly("first", "second").inOrder()
        }
}
