package app.jubudu.notification

import android.Manifest
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.delivery.CodeNotificationStyle
import app.jubudu.domain.delivery.ContactStatus
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.sms.ContactsSource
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
 * The router's code delivery: effects run in the decided order with fakes for
 * the clipboard, notifier and repository, and each mode / contact state /
 * mute / mark-read combination reaches the right effects. The pure decision
 * table is CodeDeliveryTest; this proves the router honours it.
 */
@RunWith(RobolectricTestRunner::class)
class CodeDeliveryRoutingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = FakeSettingsRepository()
    private val sectionGate = NotificationSectionGate(settings)
    private val mutedGate = MutedSenderGate(settings)
    private val iconFactory = SenderIconFactory(context)
    private val events = mutableListOf<String>()

    private val rawResolver =
        object : NotificationSenderResolver(context, ContactsSource(context), SenderIdLookup { null }) {
            override fun resolve(sender: String) = NotificationSender(name = sender, monogram = "X")
        }

    private var codeSettings = CodeDeliverySettings()
    private var contact = ContactStatus.NO
    private var contactLookups = 0
    private var locked = false
    private var now = 5_000L
    private var canPost = true
    private var copyThrows = false
    private var markReadThrows = false

    private val effects =
        object : CodeEffects {
            override fun copy(code: String) {
                if (copyThrows) throw SecurityException("blocked")
                events += "copy:$code"
            }

            override suspend fun canPostCodeNotification() = canPost

            override suspend fun markRead(messageId: Long) {
                if (markReadThrows) error("db")
                events += "markRead:$messageId"
            }

            override suspend fun notify(
                message: MessageEntity,
                code: String,
                style: CodeNotificationStyle,
                settings: CodeDeliverySettings,
            ) {
                events += "notify:$style"
            }

            override fun requestPopup(message: MessageEntity) {
                events += "popup"
            }
        }

    private val router =
        IncomingMessageRouter(
            context = context,
            settingsRepository = settings,
            otpNotifier = OtpNotifier(context, rawResolver, iconFactory, sectionGate, mutedGate),
            messageNotifier = MessageNotifier(context, rawResolver, iconFactory, sectionGate, mutedGate),
            transactionNotifier =
                TransactionNotifier(
                    context,
                    Json { ignoreUnknownKeys = true },
                    rawResolver,
                    iconFactory,
                    sectionGate,
                    mutedGate,
                    GregorianCalendarProvider,
                ),
            mutedSenderGate = mutedGate,
            applicationScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            codeSettings = { codeSettings },
            contactChecker =
                ContactStatusChecker {
                    contactLookups++
                    contact
                },
            deviceState =
                object : DeviceState {
                    override fun isLocked() = locked

                    override fun isShowingConversation(threadId: Long) = false
                },
            codeEffects = effects,
            clock = WallClock { now },
        )

    private fun otp(
        sender: String = "VM-TESTBK",
        code: String? = "482913",
    ) = MessageEntity(
        id = 7L,
        threadId = 3L,
        sender = sender,
        normalizedSender = SenderNormalizer.normalize(sender),
        body = "Your code is $code",
        timestamp = 1_000L,
        category = Category.OTP,
        extractedOtp = code,
    )

    @Test
    fun `copy and notify runs copy then notify`() {
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("copy:482913", "notify:CODE").inOrder()
    }

    @Test
    fun `mark read sits between copy and notify`() {
        codeSettings = CodeDeliverySettings(markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("copy:482913", "markRead:7", "notify:CODE").inOrder()
    }

    @Test
    fun `copy silently copies and leaves the ordinary notification`() {
        codeSettings = CodeDeliverySettings(mode = CodeArrivalMode.COPY_SILENT)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("copy:482913", "notify:NORMAL").inOrder()
    }

    @Test
    fun `popup mode requests the popup after the heads-up fallback`() {
        codeSettings = CodeDeliverySettings(mode = CodeArrivalMode.POPUP)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("notify:HEADS_UP", "popup").inOrder()
    }

    @Test
    fun `off mode only lets the ordinary notification through`() {
        codeSettings = CodeDeliverySettings(mode = CodeArrivalMode.OFF, markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("notify:NORMAL")
    }

    @Test
    fun `a contact is never used when the switch is on`() {
        contact = ContactStatus.YES
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("notify:NORMAL")
    }

    @Test
    fun `unknown contact status counts as not a contact`() {
        contact = ContactStatus.UNKNOWN
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("copy:482913", "notify:CODE").inOrder()
    }

    @Test
    fun `a contact is handled when the switch is off and is not even looked up`() {
        contact = ContactStatus.YES
        codeSettings = CodeDeliverySettings(neverFromContacts = false)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("copy:482913", "notify:CODE").inOrder()
        assertThat(contactLookups).isEqualTo(0)
    }

    @Test
    fun `a muted sender still gets the code actions`() {
        runBlocking {
            settings.setMutedSenders(setOf("TESTBK"))
            router.route(otp())
        }
        assertThat(events).containsExactly("copy:482913", "notify:CODE").inOrder()
    }

    @Test
    fun `a muted sender in silent mode copies and posts nothing`() {
        codeSettings = CodeDeliverySettings(mode = CodeArrivalMode.COPY_SILENT)
        runBlocking {
            settings.setMutedSenders(setOf("TESTBK"))
            router.route(otp())
        }
        assertThat(events).containsExactly("copy:482913")
    }

    @Test
    fun `without the contacts permission the checker says unknown`() {
        val checker = ProviderContactStatusChecker(context, ContactsSource(context))
        assertThat(runBlocking { checker.check("+989000000001") }).isEqualTo(ContactStatus.UNKNOWN)
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.READ_CONTACTS)
        assertThat(runBlocking { checker.check("+989000000001") }).isEqualTo(ContactStatus.NO)
    }

    @Test
    fun `real effects - mark read cancels, so the code notification is posted after it and survives`() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)!!
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val otpNotifier = OtpNotifier(context, rawResolver, iconFactory, sectionGate, mutedGate)
        val message = otp()
        val real =
            DefaultCodeEffects(
                context,
                otpNotifier,
                MessageNotifier(context, rawResolver, iconFactory, sectionGate, mutedGate),
                CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            ) { id ->
                // What MessageRepositoryImpl#markRead does for a read message: cancel its notifications.
                otpNotifier.cancel(id)
            }
        val deliver =
            IncomingMessageRouter(
                context = context,
                settingsRepository = settings,
                otpNotifier = otpNotifier,
                messageNotifier = MessageNotifier(context, rawResolver, iconFactory, sectionGate, mutedGate),
                transactionNotifier =
                    TransactionNotifier(
                        context,
                        Json { ignoreUnknownKeys = true },
                        rawResolver,
                        iconFactory,
                        sectionGate,
                        mutedGate,
                        GregorianCalendarProvider,
                    ),
                mutedSenderGate = mutedGate,
                applicationScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
                codeSettings = { CodeDeliverySettings(markRead = true) },
                contactChecker = { ContactStatus.NO },
                deviceState = AndroidDeviceState(context),
                codeEffects = real,
                clock = WallClock { now },
            )
        runBlocking { deliver.route(message) }
        val clip = clipboard.primaryClip
        assertThat(clip?.getItemAt(0)?.text?.toString()).isEqualTo("482913")
        assertThat(manager.activeNotifications.map { it.id }).contains(NotificationIds.otp(message.id))
    }

    @Test
    fun `a throwing copy still leaves the code notification with its Copy action`() {
        copyThrows = true
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("notify:CODE")
    }

    @Test
    fun `a throwing copy with mark read on still marks read because the notification shows the code`() {
        copyThrows = true
        codeSettings = CodeDeliverySettings(markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("markRead:7", "notify:CODE").inOrder()
    }

    @Test
    fun `a failed copy in silent mode marks nothing read, nobody saw the code`() {
        copyThrows = true
        codeSettings = CodeDeliverySettings(mode = CodeArrivalMode.COPY_SILENT, markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("notify:NORMAL")
    }

    @Test
    fun `a throwing mark read does not stop the notification`() {
        markReadThrows = true
        codeSettings = CodeDeliverySettings(markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("copy:482913", "notify:CODE").inOrder()
    }

    @Test
    fun `popup mode with notifications blocked marks nothing read`() {
        canPost = false
        codeSettings = CodeDeliverySettings(mode = CodeArrivalMode.POPUP, markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).doesNotContain("markRead:7")
    }

    @Test
    fun `copy and notify with notifications blocked still copies and marks read because it was copied`() {
        canPost = false
        codeSettings = CodeDeliverySettings(markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsAtLeast("copy:482913", "markRead:7").inOrder()
    }

    @Test
    fun `an old code message gets only the ordinary notification`() {
        now = 1_000L + 3L * 60 * 60 * 1000
        codeSettings = CodeDeliverySettings(markRead = true)
        runBlocking { router.route(otp()) }
        assertThat(events).containsExactly("notify:NORMAL")
    }

    @Test
    fun `a scam flagged code message is never copied or code-notified, muted or not`() {
        runBlocking {
            router.route(otp().copy(subCategory = app.jubudu.domain.model.SubCategory.SCAM))
            settings.setMutedSenders(setOf("TESTBK"))
            router.route(otp().copy(subCategory = app.jubudu.domain.model.SubCategory.SCAM))
        }
        assertThat(events).isEmpty()
    }
}
