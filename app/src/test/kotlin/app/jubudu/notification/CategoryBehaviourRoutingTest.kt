package app.jubudu.notification

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CategoryBehaviour
import app.jubudu.domain.model.CategoryBehaviours
import app.jubudu.domain.model.CategoryNotify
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

/** F26 in the router: per-category notification (on / silent / off) and mark-read on arrival, and the F24 never-retrieve switch. */
@RunWith(RobolectricTestRunner::class)
class CategoryBehaviourRoutingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = FakeSettingsRepository()
    private val gate = NotificationSectionGate(settings)
    private val mutedGate = MutedSenderGate(settings)
    private val iconFactory = SenderIconFactory(context)
    private val marked = mutableListOf<Long>()
    private var behaviours: Map<Category, CategoryBehaviour> = CategoryBehaviours.DEFAULTS
    private var neverRetrieveCodes = false

    private val resolver =
        object : NotificationSenderResolver(context, app.jubudu.sms.ContactsSource(context), SenderIdLookup { null }) {
            override fun resolve(sender: String) = NotificationSender(name = sender, monogram = "X")
        }

    private val effects =
        object : CodeEffects {
            override fun copy(code: String) = Unit

            override suspend fun markRead(messageId: Long) {
                marked += messageId
            }

            override suspend fun notify(
                message: MessageEntity,
                code: String,
                style: app.jubudu.domain.delivery.CodeNotificationStyle,
                settings: CodeDeliverySettings,
            ) = Unit

            override fun requestPopup(message: MessageEntity) = Unit
        }

    private val router =
        IncomingMessageRouter(
            context = context,
            settingsRepository = settings,
            otpNotifier = OtpNotifier(context, resolver, iconFactory, gate, mutedGate),
            messageNotifier = MessageNotifier(context, resolver, iconFactory, gate, mutedGate),
            transactionNotifier =
                TransactionNotifier(
                    context,
                    Json { ignoreUnknownKeys = true },
                    resolver,
                    iconFactory,
                    gate,
                    mutedGate,
                    GregorianCalendarProvider,
                ),
            mutedSenderGate = mutedGate,
            applicationScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            codeEffects = effects,
            clock = WallClock { 60_000L },
            categoryBehaviours = CategoryBehaviourSource { behaviours },
            neverRetrieve = NeverRetrieveSource { neverRetrieveCodes },
        )

    private fun shade() = shadowOf(context.getSystemService(NotificationManager::class.java))

    private fun message(
        id: Long,
        category: Category,
        otp: String? = null,
    ) = MessageEntity(
        id = id,
        threadId = id,
        sender = "TESTCO",
        normalizedSender = "TESTCO",
        body = "Test message body",
        timestamp = 1_000L,
        category = category,
        extractedOtp = otp,
    )

    private fun posted(id: Long) = shade().getNotification(NotificationIds.messageThread(id))

    @Test
    fun `defaults make spam silent and read, promotions silent and unread`() =
        runBlocking<Unit> {
            router.route(message(1, Category.SPAM))
            router.route(message(2, Category.PROMOTIONAL))
            assertThat(posted(1)).isNull()
            assertThat(posted(2)).isNull()
            assertThat(marked).containsExactly(1L)
        }

    @Test
    fun `other categories keep notifying and stay unread`() =
        runBlocking<Unit> {
            router.route(message(3, Category.PERSONAL))
            assertThat(posted(3)).isNotNull()
            assertThat(marked).isEmpty()
        }

    @Test
    fun `silent posts to the quiet channel`() =
        runBlocking<Unit> {
            behaviours = mapOf(Category.PERSONAL to CategoryBehaviour(CategoryNotify.SILENT, markRead = false))
            router.route(message(4, Category.PERSONAL))
            assertThat(posted(4).channelId).isEqualTo(Channels.QUIET)
        }

    @Test
    fun `off with mark read marks read and posts nothing`() =
        runBlocking<Unit> {
            behaviours = mapOf(Category.UNKNOWN to CategoryBehaviour(CategoryNotify.OFF, markRead = true))
            router.route(message(5, Category.UNKNOWN))
            assertThat(posted(5)).isNull()
            assertThat(marked).containsExactly(5L)
        }

    @Test
    fun `a code ignores the category behaviour`() =
        runBlocking<Unit> {
            behaviours = mapOf(Category.OTP to CategoryBehaviour(CategoryNotify.OFF, markRead = true))
            router.route(message(6, Category.OTP, otp = "482913"))
            // The code delivery decides (copy, mark read per code settings); the category row does not mark it read.
            assertThat(marked).isEmpty()
        }

    @Test
    fun `never retrieve code from a conversation stops the code delivery`() =
        runBlocking<Unit> {
            neverRetrieveCodes = true
            router.route(message(7, Category.OTP, otp = "482913"))
            assertThat(shade().allNotifications).isEmpty()
        }
}
