package app.jubudu.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.jubudu.data.backup.BackupManager
import app.jubudu.data.backup.RoomUserRuleStore
import app.jubudu.data.backup.SettingsBackupManager
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.repository.SenderBlocker
import app.jubudu.domain.model.BinRetention
import app.jubudu.data.repository.SenderMuter
import app.jubudu.data.rules.RuleImporter
import app.jubudu.testing.FakeMessageRepository
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.InMemoryPreferencesDataStore
import app.jubudu.testing.ViewModelDatabaseFixture
import app.jubudu.ui.common.UiPrefs
import app.jubudu.ui.composemsg.ContactSuggestions
import app.jubudu.ui.finance.BalanceVisibility
import app.jubudu.work.ReminderAlarmScheduler
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelBinRetentionTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private val fixture = ViewModelDatabaseFixture()
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = FakeSettingsRepository()
    private val messageRepository = FakeMessageRepository()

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

    private fun viewModel(): SettingsViewModel {
        val json = Json { ignoreUnknownKeys = true }
        val messages = messageRepository
        val senderMuter = SenderMuter(settings)
        val vm =
            SettingsViewModel(
                context = context,
                settings = settings,
                uiPrefs = UiPrefs(InMemoryPreferencesDataStore()),
                messageRepository = messages,
                senderBlocker = SenderBlocker(settings, messages, senderMuter, InMemoryPreferencesDataStore(), scope),
                senderMuter = senderMuter,
                contactSuggestions = ContactSuggestions(context),
                backupManager = BackupManager(db, json),
                settingsBackupManager =
                    SettingsBackupManager(
                        InMemoryPreferencesDataStore(),
                        json,
                        appVersion = "test",
                        userRules = RoomUserRuleStore(db),
                        ruleImporter = RuleImporter(json),
                    ),
                workManager = WorkManager.getInstance(context),
                balanceVisibility = BalanceVisibility(),
                reminderAlarmScheduler = ReminderAlarmScheduler(context, db.reminderDao(), settings),
                ioDispatcher = dispatcher,
            )
        return fixture.own(vm)
    }

    @Test
    fun `shortening the retention with entries to purge asks first and saves only on confirm`() =
        runTest(dispatcher) {
            messageRepository.expiredBinCount = 4
            val viewModel = viewModel()

            viewModel.setBinRetention(BinRetention.DAYS_7)
            advanceUntilIdle()

            assertThat(settings.binRetention.value).isEqualTo(BinRetention.DAYS_30)
            assertThat(viewModel.pendingBinRetention.value).isEqualTo(PendingBinRetention(BinRetention.DAYS_7, 4))

            viewModel.confirmBinRetention()
            advanceUntilIdle()

            assertThat(settings.binRetention.value).isEqualTo(BinRetention.DAYS_7)
            assertThat(viewModel.pendingBinRetention.value).isNull()
        }

    @Test
    fun `dismissing the confirmation keeps the old retention`() =
        runTest(dispatcher) {
            messageRepository.expiredBinCount = 2
            val viewModel = viewModel()
            viewModel.setBinRetention(BinRetention.DAYS_7)
            advanceUntilIdle()

            viewModel.dismissBinRetention()
            advanceUntilIdle()

            assertThat(settings.binRetention.value).isEqualTo(BinRetention.DAYS_30)
            assertThat(viewModel.pendingBinRetention.value).isNull()
        }

    @Test
    fun `a shorter retention that purges nothing, or a longer one, saves without asking`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            messageRepository.expiredBinCount = 0
            viewModel.setBinRetention(BinRetention.DAYS_7)
            advanceUntilIdle()
            assertThat(settings.binRetention.value).isEqualTo(BinRetention.DAYS_7)

            messageRepository.expiredBinCount = 9
            viewModel.setBinRetention(BinRetention.FOREVER)
            advanceUntilIdle()
            assertThat(settings.binRetention.value).isEqualTo(BinRetention.FOREVER)
            assertThat(viewModel.pendingBinRetention.value).isNull()
        }
}
