package app.jubudu.ui.inbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.turbine.test
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.repository.SenderBlocker
import app.jubudu.data.repository.SenderMuter
import app.jubudu.data.repository.UndoManager
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.InboxPill
import app.jubudu.sms.ContactsSource
import app.jubudu.testing.FakeMessageRepository
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.InMemoryPreferencesDataStore
import app.jubudu.testing.ViewModelDatabaseFixture
import app.jubudu.work.CatchUpSyncScheduler
import app.jubudu.work.SyncCheckpointStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** F19: the view-model half of a pill's long-press "Mark all as read" and "Hide this category". */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class InboxCategoryMenuViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var repository: FakeMessageRepository
    private lateinit var settings: FakeSettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        db =
            fixture
                .onDatabase(Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java))
                .allowMainThreadQueries()
                .build()
        repository = FakeMessageRepository()
        settings = FakeSettingsRepository()
    }

    @After
    fun tearDown() {
        WorkManager
            .getInstance(context)
            .cancelAllWork()
            .result
            .get()
        scope.cancel()
        fixture.close(db)
        Dispatchers.resetMain()
    }

    private fun viewModel(): InboxViewModel {
        val senderMuter = SenderMuter(settings)
        val vm =
            InboxViewModel(
                context = context,
                messageRepository = repository,
                undoManager = UndoManager(repository, scope, { true }),
                senderBlocker = SenderBlocker(settings, repository, senderMuter, InMemoryPreferencesDataStore(), scope),
                senderMuter = senderMuter,
                senderIdLookup = SenderIdLookup { null },
                contactsSource = ContactsSource(context),
                settings = settings,
                catchUpSyncScheduler =
                    CatchUpSyncScheduler(
                        context,
                        db.messageDao(),
                        WorkManager.getInstance(context),
                        SyncCheckpointStore(InMemoryPreferencesDataStore()),
                        dispatcher,
                    ),
                workManager = WorkManager.getInstance(context),
                ioDispatcher = dispatcher,
            )
        return fixture.own(vm)
    }

    @Test
    fun `request opens a prompt with the conversation count and confirm marks that pill`() =
        runTest(dispatcher) {
            repository.unreadConversations = 3
            val vm = viewModel()

            vm.requestMarkAllRead(InboxPill.PROMOTIONAL)
            advanceUntilIdle()
            assertThat(vm.markAllReadPrompt.value).isEqualTo(MarkAllReadPrompt(InboxPill.PROMOTIONAL, 3))
            assertThat(repository.markCategoryReadCalls).isEmpty()

            vm.markAllReadEventFlow.test {
                vm.confirmMarkAllRead()
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(MarkAllReadResult(3))
            }
            assertThat(repository.markCategoryReadCalls).containsExactly(Category.PROMOTIONAL)
            assertThat(vm.markAllReadPrompt.value).isNull()
        }

    @Test
    fun `dismissing the prompt marks nothing`() =
        runTest(dispatcher) {
            repository.unreadConversations = 2
            val vm = viewModel()

            vm.requestMarkAllRead(InboxPill.SPAM)
            advanceUntilIdle()
            vm.dismissMarkAllRead()
            vm.confirmMarkAllRead()
            advanceUntilIdle()

            assertThat(vm.markAllReadPrompt.value).isNull()
            assertThat(repository.markCategoryReadCalls).isEmpty()
        }

    @Test
    fun `no unread conversations means no prompt but a Nothing-unread event`() =
        runTest(dispatcher) {
            repository.unreadConversations = 0
            val vm = viewModel()

            vm.markAllReadEventFlow.test {
                vm.requestMarkAllRead(InboxPill.OTP)
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(MarkAllReadResult(0))
            }
            assertThat(vm.markAllReadPrompt.value).isNull()
            assertThat(repository.markCategoryReadCalls).isEmpty()
        }

    @Test
    fun `markable count comes from the repository query`() =
        runTest(dispatcher) {
            repository.unreadConversations = 4
            assertThat(viewModel().markableConversations(InboxPill.SPAM)).isEqualTo(4)
        }

    @Test
    fun `hiding announces itself and Undo removes the pill from the hidden set again`() =
        runTest(dispatcher) {
            val vm = viewModel()

            vm.pillHiddenEventFlow.test {
                vm.hidePill(InboxPill.OTP)
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(PillHiddenEvent(InboxPill.OTP))
            }
            assertThat(settings.inboxHiddenPills.first()).containsExactly(InboxPill.OTP)

            vm.unhidePill(InboxPill.OTP)
            advanceUntilIdle()
            assertThat(settings.inboxHiddenPills.first()).isEmpty()
        }

    @Test
    fun `hide this category adds the pill to the hidden-pills setting`() =
        runTest(dispatcher) {
            val vm = viewModel()

            vm.hidePill(InboxPill.PROMOTIONAL)
            advanceUntilIdle()
            vm.hidePill(InboxPill.SPAM)
            advanceUntilIdle()

            assertThat(settings.inboxHiddenPills.first()).containsExactly(InboxPill.PROMOTIONAL, InboxPill.SPAM)
        }
}
