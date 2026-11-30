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
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.repository.UndoManager
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.DelayedSendDelay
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
import app.jubudu.sms.PendingSend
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
import app.jubudu.ui.common.ComposerHandOff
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
 * Delayed sending (GitHub #40) at the ViewModel seam:
 * - OFF (the default, per the maintainer's decision) keeps Send immediate;
 * - ON turns a plain Send into a durable SCHEDULED row at now+delay - the
 *   pending state - with a [SendEvent.Delayed] driving the cancel snackbar
 *   and NOTHING handed to the radio yet;
 * - Cancel before expiry restores the typed text into the composer;
 * - Cancel after the fire restores nothing and reports an honest
 *   "Message sent" instead ([SendEvent.Sent]).
 * The cancel/fire race itself is proven in DelayedSendRaceTest.
 */
@RunWith(RobolectricTestRunner::class)
class ConversationViewModelDelayedSendTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var dao: MessageDao
    private lateinit var repository: FakeMessageRepository
    private lateinit var settings: FakeSettingsRepository
    private lateinit var gateway: FakeSmsGateway
    private lateinit var scheduler: MessageScheduler
    private lateinit var smsSender: SmsSender
    private val handOffs = ComposerHandOffs()

    // CopyOnWrite: appended by the collector coroutine while awaitUntil iterates.
    private val events = java.util.concurrent.CopyOnWriteArrayList<SendEvent>()
    private val jobs = mutableListOf<Job>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            fixture
                .onDatabase(Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java))
                .allowMainThreadQueries()
                .build()
        dao = db.messageDao()
        settings = FakeSettingsRepository()
        gateway = FakeSmsGateway()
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
        jobs.forEach(Job::cancel)
        fixture.close(db)
    }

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
        smsSender = SmsSender(context, dao, TelephonyWriter(context), uiPrefs, Dispatchers.Unconfined, gateway)
        scheduler = MessageScheduler(dao, smsSender, ScheduledSendAlarms(context), uiPrefs, Dispatchers.Unconfined)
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
                settings,
                OtpNotifier(context, resolver, iconFactory, NotificationSectionGate(settings), MutedSenderGate(settings)),
                MessageNotifier(context, resolver, iconFactory, NotificationSectionGate(settings), MutedSenderGate(settings)),
                TransactionNotifier(
                    context,
                    json,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(settings),
                    MutedSenderGate(settings),
                    GregorianCalendarProvider,
                ),
                MutedSenderGate(settings),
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
                composerHandOffs = handOffs,
                scheduleTipGate = ScheduleTipGate(settings),
                attachmentDao = db.attachmentDao(),
                mmsInbound = mmsInbound,
                settings = settings,
                senderMuter = SenderMuter(settings),
                json = json,
                appContext = context,
                applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                ioDispatcher = Dispatchers.Unconfined,
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        jobs += scope.launch { vm.uiState.collect {} }
        jobs += scope.launch { vm.events.collect { events += it } }
        return fixture.own(vm)
    }

    private suspend fun awaitLoaded(vm: ConversationViewModel) {
        awaitUntil {
            vm.uiState.value.address
                .isNotBlank()
        }
    }

    @Test
    fun `delayed sending OFF - the default - sends immediately with no pending row`() =
        runBlocking<Unit> {
            val vm = viewModel()
            awaitLoaded(vm)

            vm.send("right away")

            awaitUntil { gateway.sends.isNotEmpty() }
            assertThat(dao.scheduledMessages()).isEmpty()
            assertThat(gateway.lastSend?.parts).containsExactly("right away")
        }

    @Test
    fun `delayed sending ON - Send becomes a pending SCHEDULED row at now+delay, nothing on the radio yet`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            settings.delayedSendDelay.value = DelayedSendDelay.SECONDS_10
            val vm = viewModel()
            awaitLoaded(vm)
            val before = System.currentTimeMillis()

            vm.setDraft("oops typo")
            vm.send("oops typo")

            awaitUntil { dao.scheduledMessages().size == 1 }
            val row = dao.scheduledMessages().single()
            // Pending state: SCHEDULED (never "Sent" before it is), durable
            // in Room, visible in-thread as the scheduled bubble.
            assertThat(row.deliveryStatus).isEqualTo(DeliveryStatus.SCHEDULED)
            assertThat(row.scheduledAt).isAtLeast(before + DelayedSendDelay.SECONDS_10.millis)
            assertThat(gateway.sends).isEmpty()
            // The composer cleared (the send consumed the draft)...
            assertThat(vm.draft.value).isEmpty()
            // ...and the cancel snackbar was asked for.
            awaitUntil { events.any { it is SendEvent.Delayed } }
            val pending = events.filterIsInstance<SendEvent.Delayed>().single()
            assertThat(pending.messageId).isEqualTo(row.id)
            assertThat(pending.delaySeconds).isEqualTo(10)
        }

    @Test
    fun `cancel before expiry - message never sent and the typed text is back in the composer`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("oops typo")
            awaitUntil { events.any { it is SendEvent.Delayed } }
            val pending = events.filterIsInstance<SendEvent.Delayed>().single()

            vm.cancelDelayedSend(pending.messageId)

            awaitUntil { vm.draft.value == "oops typo" }
            assertThat(gateway.sends).isEmpty()
            assertThat(dao.getById(pending.messageId)).isNull()
        }

    @Test
    fun `cancel restores WITHOUT clobbering text typed during the delay`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("first thought")
            awaitUntil { events.any { it is SendEvent.Delayed } }
            val pending = events.filterIsInstance<SendEvent.Delayed>().single()
            vm.setDraft("second thought")

            vm.cancelDelayedSend(pending.messageId)

            awaitUntil { vm.draft.value == "first thought\nsecond thought" }
        }

    @Test
    fun `cancel AFTER the fire - must NOT cancel a sent message, nothing restored, honest Sent event`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("too late")
            awaitUntil { events.any { it is SendEvent.Delayed } }
            val pending = events.filterIsInstance<SendEvent.Delayed>().single()
            // The delay expires: the alarm fires the message.
            assertThat(smsSender.sendScheduled(pending.messageId)).isTrue()

            vm.cancelDelayedSend(pending.messageId)

            // The honest outcome replaces the pending bar: "Message sent".
            awaitUntil { events.any { it is SendEvent.Sent } }
            assertThat(vm.draft.value).isEmpty()
            assertThat(gateway.sends).hasSize(1)
            assertThat(dao.getById(pending.messageId)?.deliveryStatus).isEqualTo(DeliveryStatus.SENDING)
        }

    // --- F20: the pending bubble, Send now, queue order, recovery -----------

    @Test
    fun `a fresh delayed send reads as a pending bubble and a planned schedule does not`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("pending one")
            awaitUntil { dao.scheduledMessages().size == 1 }
            val row = dao.scheduledMessages().single()
            assertThat(PendingSend.isPending(row)).isTrue()
            // The marker, not the clock, decides: a planned schedule has none.
            assertThat(PendingSend.isPending(row.copy(matchedRuleId = null))).isFalse()
        }

    @Test
    fun `Send now sends at once, exactly once, even when the alarm then fires`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("hurry")
            awaitUntil { events.any { it is SendEvent.Delayed } }
            val pending = events.filterIsInstance<SendEvent.Delayed>().single()

            vm.sendDelayedNow(pending.messageId)

            awaitUntil { gateway.sends.size == 1 }
            assertThat(dao.getById(pending.messageId)?.deliveryStatus).isEqualTo(DeliveryStatus.SENDING)
            // The alarm of the original delay still fires: nothing more goes out.
            scheduler.fire(pending.messageId)
            assertThat(gateway.sends).hasSize(1)
            assertThat(gateway.lastSend?.parts).containsExactly("hurry")
        }

    @Test
    fun `several pending messages queue in the order they were sent, even when the delay is shortened between them`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            settings.delayedSendDelay.value = DelayedSendDelay.SECONDS_30
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("first")
            awaitUntil { dao.scheduledMessages().size == 1 }
            settings.delayedSendDelay.value = DelayedSendDelay.SECONDS_3
            vm.send("second")
            awaitUntil { dao.scheduledMessages().size == 2 }

            val byFire = dao.scheduledMessages().sortedBy { it.scheduledAt }
            assertThat(byFire.map { it.body }).containsExactly("first", "second").inOrder()
            assertThat(byFire[1].scheduledAt!!).isGreaterThan(byFire[0].scheduledAt!!)
        }

    @Test
    fun `leaving the screen does not cancel - after process death the scheduler sends the overdue message once`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            vm.send("survives")
            awaitUntil { dao.scheduledMessages().size == 1 }
            assertThat(gateway.sends).isEmpty()

            // Process death: a brand-new scheduler (nothing in memory) re-arms from Room;
            // the delay has run out by then, so the message fires right away - after
            // a reboot too, as long as it is within the grace period (later it fails with Retry).
            val rebornPrefs = UiPrefs(PreferenceDataStoreFactory.create { File.createTempFile("ui_settings", ".preferences_pb") })
            val reborn = MessageScheduler(dao, smsSender, ScheduledSendAlarms(context), rebornPrefs, Dispatchers.Unconfined)
            reborn.rearmAll(nowMs = System.currentTimeMillis() + 60_000L)

            assertThat(gateway.sends).hasSize(1)
            assertThat(gateway.lastSend?.parts).containsExactly("survives")
            assertThat(dao.scheduledMessages()).isEmpty()
        }

    @Test
    fun `a message the scheduler sends at its planned time has no delay`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            val vm = viewModel()
            awaitLoaded(vm)
            val id = scheduler.schedule("+15550001234", "planned", null, System.currentTimeMillis() + 3_600_000L)

            scheduler.fire(id)

            assertThat(gateway.sends).hasSize(1)
        }

    // --- inherited from the new-message composer (issue #119) ---------------

    @Test
    fun `a delayed send handed over by the composer gets its Cancel bar HERE, for the time left`() =
        runBlocking<Unit> {
            settings.delayedSendEnabled.value = true
            // The composer's send: the SAME dispatcher persisted the pending
            // row and navigated here with the hand-off.
            val uiPrefs = UiPrefs(PreferenceDataStoreFactory.create { File.createTempFile("ui_settings", ".preferences_pb") })
            val sender = SmsSender(context, dao, TelephonyWriter(context), uiPrefs, Dispatchers.Unconfined, gateway)
            val pendingId =
                MessageScheduler(dao, sender, ScheduledSendAlarms(context), uiPrefs, Dispatchers.Unconfined)
                    .schedule("+15550001234", "from the composer", null, System.currentTimeMillis() + 10_000L, delayedSend = true)
            handOffs.stash(THREAD_ID, ComposerHandOff(delayedMessageId = pendingId))

            val vm = viewModel()

            awaitUntil { events.any { it is SendEvent.Delayed } }
            val pending = events.filterIsInstance<SendEvent.Delayed>().single()
            assertThat(pending.messageId).isEqualTo(pendingId)
            assertThat(pending.delaySeconds).isIn(1..10)
            // Taken exactly once: a second conversation open inherits nothing.
            assertThat(handOffs.take(THREAD_ID)).isNull()

            // And its Cancel is the conversation's own: row gone, text back.
            vm.cancelDelayedSend(pendingId)
            awaitUntil { vm.draft.value == "from the composer" }
            assertThat(dao.getById(pendingId)).isNull()
            assertThat(gateway.sends).isEmpty()
        }

    @Test
    fun `a delayed send that already fired before the hand-off landed shows no bar`() =
        runBlocking<Unit> {
            val uiPrefs = UiPrefs(PreferenceDataStoreFactory.create { File.createTempFile("ui_settings", ".preferences_pb") })
            val sender = SmsSender(context, dao, TelephonyWriter(context), uiPrefs, Dispatchers.Unconfined, gateway)
            val pendingId =
                MessageScheduler(dao, sender, ScheduledSendAlarms(context), uiPrefs, Dispatchers.Unconfined)
                    .schedule("+15550001234", "already gone", null, System.currentTimeMillis() + 1_000L, delayedSend = true)
            assertThat(sender.sendScheduled(pendingId)).isTrue()
            handOffs.stash(THREAD_ID, ComposerHandOff(delayedMessageId = pendingId))

            viewModel()

            delay(200)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(events.filterIsInstance<SendEvent.Delayed>()).isEmpty()
        }

    @Test
    fun `text carried from the composer is in the compose bar but not saved as this thread's draft until edited`() =
        runBlocking<Unit> {
            handOffs.stash(THREAD_ID, ComposerHandOff(draft = "typed in the composer"))

            val vm = viewModel()

            awaitUntil { vm.draft.value == "typed in the composer" }
            // Untouched, it is not this thread's draft: Back out after a
            // mis-tap leaves no stale "Draft" on the wrong conversation.
            delay(100)
            assertThat(repository.drafts).doesNotContainKey(THREAD_ID)
            // Edited here, it becomes the thread's draft like any typing.
            vm.setDraft("typed in the composer, and more")
            awaitUntil { repository.drafts[THREAD_ID] == "typed in the composer, and more" }
        }

    // --- Textra-style composer Undo / Send now over the waiting batch -------

    private suspend fun twoPending(vm: ConversationViewModel) {
        // The thread exists in Room, so the pending rows land in THIS conversation (as on the phone).
        dao.insert(
            MessageEntity(
                threadId = THREAD_ID,
                sender = "+15550001234",
                normalizedSender = SenderNormalizer.normalize("+15550001234"),
                body = "hi",
                timestamp = 1L,
                isRead = true,
                category = Category.PERSONAL,
            ),
        )
        settings.delayedSendEnabled.value = true
        settings.delayedSendDelay.value = DelayedSendDelay.SECONDS_30
        awaitLoaded(vm)
        vm.send("first")
        awaitUntil { dao.scheduledMessages().size == 1 }
        vm.send("second")
        awaitUntil {
            vm.pendingBatch.value
                ?.ids
                ?.size == 2
        }
    }

    @Test
    fun `the conversation's waiting delayed sends are one batch in fire order, ending at the last fire time`() =
        runBlocking<Unit> {
            val vm = viewModel()
            twoPending(vm)
            val rows = dao.scheduledMessages().sortedBy { it.scheduledAt }
            val batch = vm.pendingBatch.value!!
            assertThat(batch.ids).containsExactlyElementsIn(rows.map { it.id }).inOrder()
            assertThat(batch.fireAtMs).isEqualTo(rows.last().scheduledAt)
        }

    @Test
    fun `Undo removes the whole queued batch, nothing is sent, and both texts come back oldest first`() =
        runBlocking<Unit> {
            val vm = viewModel()
            twoPending(vm)

            vm.undoPendingBatch()

            awaitUntil { vm.draft.value == "first\nsecond" }
            awaitUntil { vm.pendingBatch.value == null }
            assertThat(dao.scheduledMessages()).isEmpty()
            assertThat(gateway.sends).isEmpty()
        }

    @Test
    fun `Undo after the oldest already fired restores only the rest - never a duplicate`() =
        runBlocking<Unit> {
            val vm = viewModel()
            twoPending(vm)
            val oldest =
                vm.pendingBatch.value!!
                    .ids
                    .first()
            assertThat(smsSender.sendScheduled(oldest)).isTrue()

            vm.undoPendingBatch()

            awaitUntil { vm.draft.value == "second" }
            assertThat(gateway.sends).hasSize(1)
            assertThat(gateway.lastSend?.parts).containsExactly("first")
        }

    @Test
    fun `Send on the composer while a batch waits sends the whole batch now, in order, exactly once`() =
        runBlocking<Unit> {
            val vm = viewModel()
            twoPending(vm)
            val ids = vm.pendingBatch.value!!.ids

            vm.sendPendingBatchNow()

            awaitUntil { gateway.sends.size == 2 }
            assertThat(gateway.sends.map { it.parts }).containsExactly(listOf("first"), listOf("second")).inOrder()
            ids.forEach { scheduler.fire(it) }
            assertThat(gateway.sends).hasSize(2)
            awaitUntil { vm.pendingBatch.value == null }
        }

    private companion object {
        const val THREAD_ID = 7L
    }
}
