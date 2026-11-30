package app.jubudu.work

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.db.ProviderMmsTombstoneEntity
import app.jubudu.data.db.ProviderTombstoneEntity
import app.jubudu.data.repository.MessageRepositoryImpl
import app.jubudu.data.repository.TombstonePruner
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.BinRetention
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.OtpAutoDeletePolicy
import app.jubudu.sms.ProviderDeleteGuard
import app.jubudu.sms.TelephonyWriter
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.RecordingSmsProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Worker-level tests of the two automatic delete paths (old-code clean-up, bin purge). */
@RunWith(RobolectricTestRunner::class)
class AutoDeleteWorkersTest {
    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val settings = FakeSettingsRepository()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RecordingSmsProvider.install(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val json = Json { ignoreUnknownKeys = true }
        val writer = TelephonyWriter(context, ProviderDeleteGuard { false })
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore),
                json = json,
                systemSmsDeleter = writer,
                systemSmsReinserter = writer,
                recycleBinEnabled = { settings.recycleBinEnabled.value },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun otp(
        id: Long,
        timestamp: Long,
    ) = MessageEntity(
        id = id,
        threadId = 1L,
        sender = "sender-1",
        normalizedSender = "sender-1",
        body = "code $id",
        timestamp = timestamp,
        isRead = true,
        category = Category.OTP,
        systemSmsId = 100L + id,
    )

    private fun factory(create: (Context, WorkerParameters) -> ListenableWorker) =
        object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = create(appContext, workerParameters)
        }

    private fun runOtp(): ListenableWorker.Result =
        runBlocking {
            TestListenableWorkerBuilder<OtpAutoDeleteWorker>(context)
                .setWorkerFactory(factory { c, p -> OtpAutoDeleteWorker(c, p, db.messageDao(), repository, settings) })
                .build()
                .doWork()
        }

    private fun runPurge(): ListenableWorker.Result =
        runBlocking {
            val pruner = TombstonePruner(context, db.providerTombstoneDao(), db.providerMmsTombstoneDao())
            val workerFactory = factory { c, p -> BinPurgeWorker(c, p, repository, settings, pruner) }
            TestListenableWorkerBuilder<BinPurgeWorker>(context)
                .setWorkerFactory(workerFactory)
                .build()
                .doWork()
        }

    @Test
    fun `a code restored from the bin is not binned again by the next run`() =
        runBlocking<Unit> {
            settings.otpAutoDeletePolicy.value = OtpAutoDeletePolicy.HOURS_24
            db.messageDao().insertAll(listOf(otp(1L, timestamp = 1_000L)))

            runOtp()
            assertThat(db.messageDao().getById(1L)!!.deletedAt).isNotNull()

            repository.restoreFromBin(listOf(1L))
            runOtp()

            assertThat(db.messageDao().getById(1L)!!.deletedAt).isNull()
            assertThat(RecordingSmsProvider.deleted).isEmpty()
        }

    @Test
    fun `the watermark advances to the cutoff after a run`() =
        runBlocking<Unit> {
            settings.otpAutoDeletePolicy.value = OtpAutoDeletePolicy.HOURS_24
            db.messageDao().insertAll(listOf(otp(1L, timestamp = 1_000L)))
            runOtp()
            assertThat(settings.otpAutoDeleteLastCutoff.value).isGreaterThan(0L)
        }

    @Test
    fun `old-code clean-up with the bin off keeps the phone's copy even with the guard off`() =
        runBlocking<Unit> {
            settings.otpAutoDeletePolicy.value = OtpAutoDeletePolicy.HOURS_24
            settings.recycleBinEnabled.value = false
            db.messageDao().insertAll(listOf(otp(1L, timestamp = 1_000L)))

            runOtp()

            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(RecordingSmsProvider.deleted).isEmpty()
        }

    @Test
    fun `bin purge with FOREVER purges nothing`() =
        runBlocking<Unit> {
            settings.binRetention.value = BinRetention.FOREVER
            db.messageDao().insertAll(listOf(otp(1L, timestamp = 1_000L)))
            repository.autoDeleteMessages(listOf(1L), toBin = true)

            runPurge()

            assertThat(db.messageDao().getById(1L)).isNotNull()
        }

    @Test
    fun `bin purge with 7 days removes old entries and leaves the phone's copy with the guard off`() =
        runBlocking<Unit> {
            settings.binRetention.value = BinRetention.DAYS_7
            db.messageDao().insertAll(listOf(otp(1L, timestamp = 1_000L), otp(2L, timestamp = 2_000L)))
            repository.autoDeleteMessages(listOf(1L), toBin = true)
            Thread.sleep(5)
            repository.autoDeleteMessages(listOf(2L), toBin = true)
            // Age row 1 past 7 days.
            db.openHelper.writableDatabase.execSQL("UPDATE messages SET deletedAt = 1 WHERE id = 1")

            runPurge()

            assertThat(db.messageDao().getById(1L)).isNull()
            assertThat(db.messageDao().getById(2L)).isNotNull()
            assertThat(RecordingSmsProvider.deleted).isEmpty()
        }

    @Test
    fun `old-code clean-up run as a worker leaves a tombstone for the kept provider row`() =
        runBlocking<Unit> {
            settings.otpAutoDeletePolicy.value = OtpAutoDeletePolicy.HOURS_24
            settings.recycleBinEnabled.value = false
            db.messageDao().insertAll(listOf(otp(1L, timestamp = 1_000L)))

            runOtp()

            assertThat(db.providerTombstoneDao().existingIds(listOf(101L))).containsExactly(101L)
            assertThat(RecordingSmsProvider.deleted).isEmpty()
        }

    @Test
    fun `bin purge run as a worker prunes tombstones whose provider row is gone`() =
        runBlocking<Unit> {
            settings.binRetention.value = BinRetention.FOREVER
            // Empty providers for both stores: every tombstone is stale.
            Robolectric.setupContentProvider(CatchUpSyncSchedulerTest.FakeMmsMaxIdProvider::class.java, "mms")
            CatchUpSyncSchedulerTest.FakeMmsMaxIdProvider.maxId = null
            db.providerTombstoneDao().insertAll(listOf(ProviderTombstoneEntity(300L, 1L, 1L, 1L)))
            db.providerMmsTombstoneDao().insertAll(listOf(ProviderMmsTombstoneEntity(400L, 1L, 1L, 1L)))

            runPurge()

            assertThat(db.providerTombstoneDao().count()).isEqualTo(0)
            assertThat(db.providerMmsTombstoneDao().count()).isEqualTo(0)
        }
}
