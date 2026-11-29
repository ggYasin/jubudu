package app.jubudu.ui.conversation

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageDao
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.repository.SenderMuter
import app.jubudu.data.repository.UndoManager
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarStyleProvider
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * Schedule parity with send on the CONVERSATION screen: confirming the
 * schedule picker consumes the compose text SYNCHRONOUSLY (the field and
 * the persisted draft clear together, exactly like a send - no leftover
 * draft next to the scheduled bubble), and a double-confirm carrying the
 * same stale body snapshot is dropped - exactly one SCHEDULED row.
 */
@RunWith(RobolectricTestRunner::class)
class ConversationViewModelScheduleTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var dao: MessageDao
    private lateinit var repository: FakeMessageRepository
    private var collectJob: Job? = null

    private val future = System.currentTimeMillis() + 300_000L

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
                    CalendarStyleProvider { CalendarStyle() },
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
                sendDispatcher = OutgoingSendDispatcher(FakeSettingsRepository(), scheduler, smsSender, mmsSender, dao),
                composerHandOffs = ComposerHandOffs(),
                scheduleTipGate = ScheduleTipGate(FakeSettingsRepository()),
                attachmentDao = db.attachmentDao(),
                mmsInbound = mmsInbound,
                settings = FakeSettingsRepository(),
                senderMuter = SenderMuter(FakeSettingsRepository()),
                json = json,
                appContext = context,
                applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                ioDispatcher = Dispatchers.Unconfined,
            )
        return fixture.own(vm)
    }

    /** Subscribes uiState (WhileSubscribed) and waits for the address load. */
    private suspend fun awaitLoaded(vm: ConversationViewModel) {
        collectJob = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).launch { vm.uiState.collect {} }
        awaitUntil {
            vm.uiState.value.address
                .isNotBlank()
        }
    }

    @Test
    fun `confirming a schedule clears the compose field immediately and consumes the saved draft`() =
        runBlocking<Unit> {
            val vm = viewModel()
            awaitLoaded(vm)
            vm.setDraft("see you at nine")
            awaitUntil { repository.drafts[THREAD_ID] == "see you at nine" }

            vm.scheduleSend("see you at nine", future)

            // Synchronous consume: the field is empty the moment the picker
            // is confirmed, not when the row lands.
            assertThat(vm.draft.value).isEmpty()
            awaitUntil { dao.scheduledMessages().size == 1 }
            val row = dao.scheduledMessages().single()
            assertThat(row.deliveryStatus).isEqualTo(DeliveryStatus.SCHEDULED)
            assertThat(row.scheduledAt).isEqualTo(future)
            // The draft-consumption invariant: no leftover saved draft next
            // to the scheduled bubble.
            awaitUntil { !repository.drafts.containsKey(THREAD_ID) }
        }

    @Test
    fun `double-confirming a schedule creates exactly ONE scheduled row`() =
        runBlocking<Unit> {
            val vm = viewModel()
            awaitLoaded(vm)
            vm.setDraft("only one bubble")
            awaitUntil { repository.drafts[THREAD_ID] == "only one bubble" }

            // Both confirms carry the SAME body snapshot (a double-tap on
            // the picker's confirm button before recomposition).
            vm.scheduleSend("only one bubble", future)
            vm.scheduleSend("only one bubble", future)

            awaitUntil { dao.scheduledMessages().isNotEmpty() }
            delay(100)
            assertThat(dao.scheduledMessages()).hasSize(1)
        }

    private companion object {
        const val THREAD_ID = 7L
    }
}
