package app.jubudu.ui.conversation

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.repository.SenderMuter
import app.jubudu.data.repository.UndoManager
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.mms.AttachmentStore
import app.jubudu.mms.FakeCarrierMmsLimits
import app.jubudu.mms.MmsCapability
import app.jubudu.mms.MmsDownloader
import app.jubudu.mms.MmsGateway
import app.jubudu.mms.MmsInbound
import app.jubudu.mms.MmsRadioConditionsProbe
import app.jubudu.mms.MmsSender
import app.jubudu.mms.OutgoingAttachmentStager
import app.jubudu.notification.IncomingMessageRouter
import app.jubudu.notification.MessageNotifier
import app.jubudu.notification.MutedSenderGate
import app.jubudu.notification.NotificationSectionGate
import app.jubudu.notification.NotificationSenderResolver
import app.jubudu.notification.OtpNotifier
import app.jubudu.notification.SenderIconFactory
import app.jubudu.notification.TransactionNotifier
import app.jubudu.sms.ContactsSource
import app.jubudu.sms.OutgoingSendDispatcher
import app.jubudu.sms.SimChoiceStore
import app.jubudu.sms.SimInfo
import app.jubudu.sms.SmsSender
import app.jubudu.sms.SubscriptionSource
import app.jubudu.sms.TelephonyWriter
import app.jubudu.testing.FakeMessageRepository
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.FakeSmsGateway
import app.jubudu.testing.GregorianCalendarProvider
import app.jubudu.testing.ViewModelDatabaseFixture
import app.jubudu.ui.common.ComposerHandOffs
import app.jubudu.ui.common.ScheduleTipGate
import app.jubudu.ui.common.UiPrefs
import app.jubudu.work.MessageScheduler
import app.jubudu.work.ScheduledSendAlarms
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * F13: tapping a message's time flips the global calendar setting through the view model, only while
 * `date_tap_switches_calendar` is on. One shared [FakeSettingsRepository] plays the DataStore. Fixtures are synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class ConversationViewModelDateTapTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(120)

    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var dao: MessageDao
    private lateinit var repository: FakeMessageRepository
    private var collectJob: Job? = null

    /** The one settings store the view model reads and the muter writes. */
    private val settings = FakeSettingsRepository()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            fixture
                .onDatabase(Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java))
                .allowMainThreadQueries()
                .build()
        dao = db.messageDao()
        repository =
            object : FakeMessageRepository() {
                override suspend fun firstInThread(threadId: Long): MessageEntity? =
                    MessageEntity(
                        id = 1L,
                        threadId = threadId,
                        sender = "+15550001234",
                        normalizedSender = "5550001234",
                        body = "hi",
                        timestamp = 1L,
                        isRead = true,
                        category = Category.PERSONAL,
                    )
            }
    }

    @After
    fun tearDown() {
        collectJob?.cancel()
        fixture.close(db)
    }

    /** Polls [condition], draining the main looper (stateIn shares on Main). */
    private suspend fun awaitUntil(
        timeoutMs: Long = 5_000,
        condition: suspend () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.currentTimeMillis() < deadline) { "condition not met within ${timeoutMs}ms" }
            delay(10)
        }
    }

    private class FakeSubscriptionSource : SubscriptionSource {
        override fun activeSims(): List<SimInfo> = emptyList()

        override fun defaultSmsSubscriptionId(): Int? = null

        override fun defaultDataSubscriptionId(): Int? = null
    }

    private class FakeMmsGateway : MmsGateway {
        override fun sendMultimediaMessage(
            messageId: Long,
            subscriptionId: Int?,
            pduFile: File,
            sentIntent: android.app.PendingIntent,
        ) = Unit
    }

    private fun viewModel(): ConversationViewModel {
        val uiPrefs =
            UiPrefs(
                PreferenceDataStoreFactory.create {
                    File.createTempFile("ui_settings", ".preferences_pb")
                },
            )
        val smsSender =
            SmsSender(context, dao, TelephonyWriter(context), uiPrefs, Dispatchers.Unconfined, FakeSmsGateway())
        val mmsSender =
            MmsSender(
                context,
                dao,
                db.attachmentDao(),
                AttachmentStore(context),
                OutgoingAttachmentStager(context, FakeCarrierMmsLimits()),
                FakeMmsGateway(),
                MmsRadioConditionsProbe(context, FakeSubscriptionSource()),
                FakeCarrierMmsLimits(),
                Dispatchers.Unconfined,
            )
        val json = Json { ignoreUnknownKeys = true }
        val resolver = NotificationSenderResolver(context, ContactsSource(context), SenderIdLookup { null })
        val iconFactory = SenderIconFactory(context)
        val router =
            IncomingMessageRouter(
                context,
                FakeSettingsRepository(),
                OtpNotifier(
                    context,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
                MessageNotifier(
                    context,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
                TransactionNotifier(
                    context,
                    json,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                    GregorianCalendarProvider,
                ),
                MutedSenderGate(FakeSettingsRepository()),
                CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            )
        val mmsInbound =
            MmsInbound(
                repository,
                object : MmsDownloader {
                    override fun download(
                        messageId: Long,
                        contentLocation: String,
                        attempt: Int,
                        subscriptionId: Int?,
                    ) = Unit
                },
                AttachmentStore(context),
                router,
            )
        val scheduler = MessageScheduler(dao, smsSender, ScheduledSendAlarms(context), uiPrefs, Dispatchers.Unconfined)
        val vm =
            ConversationViewModel(
                savedStateHandle = SavedStateHandle(mapOf("threadId" to THREAD_ID)),
                messageRepository = repository,
                undoManager = UndoManager(repository, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), { true }),
                senderIdLookup = SenderIdLookup { null },
                contactsSource = ContactsSource(context),
                smsSender = smsSender,
                mmsSender = mmsSender,
                attachmentStager = OutgoingAttachmentStager(context, FakeCarrierMmsLimits()),
                sentMessageWatcher = SentMessageWatcher(dao, Dispatchers.Unconfined),
                subscriptionSource = FakeSubscriptionSource(),
                simChoiceStore =
                    SimChoiceStore(
                        PreferenceDataStoreFactory.create {
                            File.createTempFile("sim_choice", ".preferences_pb")
                        },
                    ),
                mmsCapability = MmsCapability(context),
                messageScheduler = scheduler,
                sendDispatcher = OutgoingSendDispatcher(settings, scheduler, smsSender, mmsSender, dao),
                composerHandOffs = ComposerHandOffs(),
                scheduleTipGate = ScheduleTipGate(FakeSettingsRepository()),
                attachmentDao = db.attachmentDao(),
                mmsInbound = mmsInbound,
                settings = settings,
                senderMuter = SenderMuter(settings),
                json = json,
                appContext = context,
                applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                ioDispatcher = Dispatchers.Unconfined,
            )
        return fixture.own(vm)
    }

    @Test
    fun `a date tap flips the calendar between Gregorian and Shamsi, both ways`() =
        runBlocking<Unit> {
            val vm = viewModel()
            assertThat(settings.calendarSystem.value).isEqualTo(CalendarSystem.GREGORIAN)

            vm.onDateTapped()
            awaitUntil { settings.calendarSystem.value == CalendarSystem.SHAMSI }

            vm.onDateTapped()
            awaitUntil { settings.calendarSystem.value == CalendarSystem.GREGORIAN }
        }

    @Test
    fun `with the tap switch off a date tap changes nothing and dateTapEnabled follows the setting`() =
        runBlocking<Unit> {
            val vm = viewModel()
            awaitUntil { vm.dateTapEnabled.value }
            settings.setDateTapSwitchesCalendar(false)
            awaitUntil { !vm.dateTapEnabled.value }

            vm.onDateTapped()
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(settings.calendarSystem.value).isEqualTo(CalendarSystem.GREGORIAN)

            settings.setDateTapSwitchesCalendar(true)
            awaitUntil { vm.dateTapEnabled.value }
            vm.onDateTapped()
            awaitUntil { settings.calendarSystem.value == CalendarSystem.SHAMSI }
        }

    @Test
    fun `a tap announces the new calendar and undo flips back without another announcement`() =
        runBlocking<Unit> {
            val vm = viewModel()
            val seen = mutableListOf<CalendarSystem>()
            // The collector never completes on its own: cancel it or runBlocking waits forever.
            val collector = launch { vm.calendarSwitched.collect { seen += it } }

            vm.onDateTapped()
            awaitUntil { seen.size == 1 }
            assertThat(seen).containsExactly(CalendarSystem.SHAMSI)

            vm.undoCalendarSwitch()
            awaitUntil { settings.calendarSystem.value == CalendarSystem.GREGORIAN }
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(seen).containsExactly(CalendarSystem.SHAMSI)

            vm.onDateTapped()
            vm.onDateTapped()
            awaitUntil { seen.size == 3 }
            assertThat(seen).containsExactly(CalendarSystem.SHAMSI, CalendarSystem.SHAMSI, CalendarSystem.GREGORIAN).inOrder()
            collector.cancel()
        }

    companion object {
        const val THREAD_ID = 7L
    }
}
