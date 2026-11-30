package app.jubudu.notification

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.SubCategory
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.GregorianCalendarProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Fresh messages surfaced by a catch-up import must notify exactly like live
 * deliveries (same router, channels and ids - so cancellation keeps working),
 * collapse to a single summary past [CatchUpNotifier.MAX_INDIVIDUAL], and
 * stay silent when nothing is fresh (the initial onboarding import).
 */
@RunWith(RobolectricTestRunner::class)
class CatchUpNotifierTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val iconFactory = SenderIconFactory(context)

    /** Stub resolver: raw sender name, so no contacts/directory access is needed. */
    private val rawResolver =
        object : NotificationSenderResolver(
            context,
            app.jubudu.sms.ContactsSource(context),
            SenderIdLookup { null },
        ) {
            override fun resolve(sender: String) = NotificationSender(name = sender, monogram = "X")
        }

    private val settings = FakeSettingsRepository()

    /** The router's clock: the fixtures' timestamps are a few seconds after zero, so "now" starts just after them. */
    private var now = 3_000L

    private val router =
        IncomingMessageRouter(
            context = context,
            settingsRepository = settings,
            otpNotifier =
                OtpNotifier(
                    context,
                    rawResolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
            messageNotifier =
                MessageNotifier(
                    context,
                    rawResolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
            transactionNotifier =
                TransactionNotifier(
                    context,
                    json,
                    rawResolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                    GregorianCalendarProvider,
                ),
            mutedSenderGate = MutedSenderGate(settings),
            applicationScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            clock = WallClock { now },
        )
    private val notifier = CatchUpNotifier(context, router, NotificationSectionGate(FakeSettingsRepository()))

    private fun personal(
        id: Long,
        threadId: Long = id,
    ) = MessageEntity(
        id = id,
        threadId = threadId,
        sender = "987654321$id",
        normalizedSender = "987654321$id",
        body = "hey there $id",
        timestamp = 1_000L + id,
        category = Category.PERSONAL,
    )

    private val otpMessage =
        MessageEntity(
            id = 21L,
            threadId = 5L,
            sender = "AX-HDFCBK",
            normalizedSender = "HDFCBK",
            body = "123456 is your OTP",
            timestamp = 2_000L,
            category = Category.OTP,
            extractedOtp = "123456",
        )

    private val transactionMessage =
        MessageEntity(
            id = 22L,
            threadId = 6L,
            sender = "AX-ICICIB",
            normalizedSender = "ICICIB",
            body = "Rs.900 debited from a/c **1111",
            timestamp = 3_000L,
            category = Category.IMPORTANT,
            subCategory = SubCategory.TRANSACTION,
            extractedDataJson = """{"amount":"900.0","type":"debit","bank":"ICICI Bank"}""",
        )

    private fun shade() = shadowOf(context.getSystemService(NotificationManager::class.java))

    @Test
    fun `nothing fresh posts nothing`() =
        runBlocking {
            notifier.notifyFresh(emptyList(), 0)
            assertThat(shade().size()).isEqualTo(0)
        }

    @Test
    fun `few fresh messages notify individually through the live pipeline`() =
        runBlocking {
            notifier.notifyFresh(listOf(personal(1), personal(2)), 2)
            assertThat(shade().size()).isEqualTo(2)
            assertThat(shade().getNotification(NotificationIds.messageThread(1L))).isNotNull()
            assertThat(shade().getNotification(NotificationIds.messageThread(2L))).isNotNull()
            assertThat(shade().getNotification(NotificationIds.CATCH_UP_SUMMARY)).isNull()
        }

    @Test
    fun `fresh OTP routes to the OTP notifier`() =
        runBlocking {
            notifier.notifyFresh(listOf(otpMessage), 1)
            assertThat(shade().getNotification(NotificationIds.otp(otpMessage.id))).isNotNull()
        }

    private val clipboard get() = context.getSystemService(android.content.ClipboardManager::class.java)!!

    private fun clipText() =
        clipboard.primaryClip
            ?.getItemAt(0)
            ?.text
            ?.toString()

    private fun oldCode(i: Int) = otpMessage.copy(id = 100L + i, threadId = 100L + i, timestamp = 2_000L, extractedOtp = "50000$i")

    @Test
    fun `five old code messages caught up produce zero clipboard writes and no code notification`() =
        runBlocking {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("user", "user data"))
            now = 2_000L + 2L * 60 * 60 * 1000 // two hours later
            val old = (1..5).map(::oldCode)
            notifier.notifyFresh(old, old.size)
            assertThat(clipText()).isEqualTo("user data")
            old.forEach { assertThat(shade().getNotification(NotificationIds.otp(it.id))).isNull() }
        }

    @Test
    fun `a code seconds old is still copied, an old one in the same batch is not`() =
        runBlocking {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("user", "user data"))
            now = 2_000L + 2L * 60 * 60 * 1000
            notifier.notifyFresh(listOf(oldCode(1)), 1)
            assertThat(clipText()).isEqualTo("user data")
            notifier.notifyFresh(listOf(oldCode(2).copy(timestamp = now - 5_000L)), 1)
            assertThat(clipText()).isEqualTo("500002")
        }

    @Test
    fun `fresh transaction routes to the transaction notifier`() =
        runBlocking {
            notifier.notifyFresh(listOf(transactionMessage), 1)
            assertThat(shade().getNotification(NotificationIds.transaction(transactionMessage.id))).isNotNull()
        }

    @Test
    fun `blocked sender stays silent even when fresh`() =
        runBlocking {
            notifier.notifyFresh(listOf(personal(3).copy(isBlockedSender = true)), 1)
            assertThat(shade().size()).isEqualTo(0)
        }

    @Test
    fun `a muted sender stays silent even when fresh - the catch-up path cannot smuggle it back`() =
        runBlocking {
            settings.setMutedSenders(setOf("HDFCBK", "9876543213"))
            // Individual routes go through the live router, mute-gated there.
            notifier.notifyFresh(listOf(personal(3)), 1)
            assertThat(shade().size()).isEqualTo(0)
            // Changed on purpose (owner decision "codes ignore mute", WO m3-01): a muted sender's
            // verification code still gets its code notification, and nothing else.
            notifier.notifyFresh(listOf(otpMessage), 1)
            assertThat(shade().size()).isEqualTo(1)
            assertThat(shade().getNotification(NotificationIds.otp(otpMessage.id))).isNotNull()
            // The unmuted control in the same batch still notifies.
            notifier.notifyFresh(listOf(personal(3), personal(4)), 2)
            assertThat(shade().size()).isEqualTo(2)
            assertThat(shade().getNotification(NotificationIds.messageThread(4L))).isNotNull()
            // The summary count is computed by SystemSmsImporter with muted
            // senders already excluded (SystemSmsImporterTest); the notifier
            // only ever receives a count that muted senders no longer inflate.
        }

    @Test
    fun `more than the cap collapses to a single summary`() =
        runBlocking {
            // The importer only samples up to the cap; the count carries the truth.
            notifier.notifyFresh((1L..5L).map(::personal), 12)
            assertThat(shade().size()).isEqualTo(1)
            assertThat(shade().getNotification(NotificationIds.CATCH_UP_SUMMARY)).isNotNull()
        }

    @Test
    fun `reading a thread cancels the catch-up summary`() =
        runBlocking {
            notifier.notifyFresh((1L..5L).map(::personal), 12)
            assertThat(shade().getNotification(NotificationIds.CATCH_UP_SUMMARY)).isNotNull()
            NotificationDismisser(context).cancelThreads(listOf(1L))
            assertThat(shade().getNotification(NotificationIds.CATCH_UP_SUMMARY)).isNull()
        }

    @Test
    fun `reading a catch-up-notified thread cancels its notification`() =
        runBlocking {
            notifier.notifyFresh(listOf(personal(4)), 1)
            assertThat(shade().getNotification(NotificationIds.messageThread(4L))).isNotNull()
            NotificationDismisser(context).cancelThreads(listOf(4L))
            assertThat(shade().getNotification(NotificationIds.messageThread(4L))).isNull()
        }
}
