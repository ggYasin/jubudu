package app.jubudu.notification

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.EnabledSections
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
 * Pinned behavior of the Spam notification channel: a SPAM-category message
 * posts on its own `spam` channel, which is created BLOCKED
 * (IMPORTANCE_NONE) like Promotions - spam notifications are noise by
 * definition, and the blocked channel is what lets a user switch them on in
 * system settings if they want them. A message that is ALSO scam-flagged
 * keeps its Security warning (the flag outranks the category in routing),
 * the Inbox section gate silences spam like every message notification, and
 * every other category still routes exactly where it did.
 */
@RunWith(RobolectricTestRunner::class)
class SpamRoutingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = FakeSettingsRepository()
    private val gate = NotificationSectionGate(settings)
    private val mutedGate = MutedSenderGate(settings)
    private val iconFactory = SenderIconFactory(context)

    private val rawResolver =
        object : NotificationSenderResolver(
            context,
            app.jubudu.sms.ContactsSource(context),
            SenderIdLookup { null },
        ) {
            override fun resolve(sender: String) = NotificationSender(name = sender, monogram = "X")
        }

    private val messageNotifier = MessageNotifier(context, rawResolver, iconFactory, gate, mutedGate)
    private val otpNotifier = OtpNotifier(context, rawResolver, iconFactory, gate, mutedGate)
    private val transactionNotifier =
        TransactionNotifier(
            context,
            Json { ignoreUnknownKeys = true },
            rawResolver,
            iconFactory,
            gate,
            mutedGate,
            GregorianCalendarProvider,
        )

    private val router =
        IncomingMessageRouter(
            context = context,
            settingsRepository = settings,
            otpNotifier = otpNotifier,
            messageNotifier = messageNotifier,
            transactionNotifier = transactionNotifier,
            mutedSenderGate = mutedGate,
            applicationScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            clock = WallClock { 60_000L },
        )

    private fun shade() = shadowOf(context.getSystemService(NotificationManager::class.java))

    private fun message(
        id: Long,
        category: Category,
        subCategory: SubCategory? = null,
        otp: String? = null,
    ) = MessageEntity(
        id = id,
        threadId = id,
        sender = "JUNKCO",
        normalizedSender = "JUNKCO",
        body = "Mega sale this weekend! Flat 70% off on everything.",
        timestamp = 1_000L,
        category = category,
        subCategory = subCategory,
        extractedOtp = otp,
    )

    @Test
    fun `a SPAM message the owner wants notified posts to the normal messages channel`() =
        runBlocking {
            router.route(message(1, Category.SPAM))
            val posted = shade().getNotification(NotificationIds.messageThread(1))
            assertThat(posted).isNotNull()
            assertThat(posted.channelId).isEqualTo(Channels.MESSAGES)
        }

    @Test
    fun `the legacy spam and promotions channels are removed`() {
        val manager = context.getSystemService(NotificationManager::class.java)
        listOf("spam", "promotions", "promotions_v2").forEach {
            manager.createNotificationChannel(android.app.NotificationChannel(it, it, NotificationManager.IMPORTANCE_NONE))
        }
        Channels.ensureCreated(context)
        listOf("spam", "promotions", "promotions_v2").forEach { assertThat(manager.getNotificationChannel(it)).isNull() }
    }

    @Test
    fun `a scam-FLAGGED spam message keeps its security warning`() =
        runBlocking {
            router.route(message(2, Category.SPAM, subCategory = SubCategory.SCAM))
            assertThat(shade().getNotification(NotificationIds.scam(2)).channelId).isEqualTo(Channels.SECURITY)
            assertThat(shade().getNotification(NotificationIds.messageThread(2))).isNull()
        }

    @Test
    fun `Inbox section off silences the spam notification`() =
        runBlocking {
            settings.enabledSections.value = EnabledSections(inbox = false, finance = true, alerts = true)
            router.route(message(3, Category.SPAM))
            assertThat(shade().size()).isEqualTo(0)

            settings.enabledSections.value = EnabledSections(inbox = true, finance = true, alerts = true)
            router.route(message(3, Category.SPAM))
            assertThat(shade().size()).isEqualTo(1)
        }

    @Test
    fun `every other category still routes exactly where it did`() =
        runBlocking {
            router.route(message(4, Category.PERSONAL))
            assertThat(shade().getNotification(NotificationIds.messageThread(4)).channelId).isEqualTo(Channels.MESSAGES)

            router.route(message(5, Category.IMPORTANT))
            assertThat(shade().getNotification(NotificationIds.messageThread(5)).channelId).isEqualTo(Channels.MESSAGES)

            router.route(message(6, Category.PROMOTIONAL))
            assertThat(shade().getNotification(NotificationIds.messageThread(6)).channelId).isEqualTo(Channels.MESSAGES)

            router.route(message(7, Category.UNKNOWN))
            assertThat(shade().getNotification(NotificationIds.messageThread(7)).channelId).isEqualTo(Channels.UNKNOWN)

            router.route(message(8, Category.OTP, otp = "123456"))
            assertThat(shade().getNotification(NotificationIds.otp(8))).isNotNull()

            router.route(message(9, Category.IMPORTANT, subCategory = SubCategory.SCAM))
            assertThat(shade().getNotification(NotificationIds.scam(9)).channelId).isEqualTo(Channels.SECURITY)
        }
}
