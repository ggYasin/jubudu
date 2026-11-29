package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.sms.ProviderDeleteGuard
import app.jubudu.sms.TelephonyWriter
import app.jubudu.testing.RecordingSmsProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * F4: every AUTOMATIC delete (bin purge, old-code clean-up, retention) leaves
 * the phone's own copy alone whatever the delete guard says, writes a
 * tombstone, and goes to the bin when the bin is on. Only a delete the user
 * performs by hand follows the guard.
 */
@RunWith(RobolectricTestRunner::class)
class AutomaticDeleteKeepProviderTest {
    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    private lateinit var db: JubuduDatabase
    private lateinit var repository: MessageRepositoryImpl
    private var keep = true
    private var binEnabled = true
    private var blockedSenders = emptySet<String>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        RecordingSmsProvider.install(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val json = Json { ignoreUnknownKeys = true }
        val writer = TelephonyWriter(context, ProviderDeleteGuard { keep })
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
                blockedSenders = { blockedSenders },
                recycleBinEnabled = { binEnabled },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun message(
        id: Long,
        systemSmsId: Long?,
        category: Category = Category.PERSONAL,
        timestamp: Long = id,
    ) = MessageEntity(
        id = id,
        threadId = 1L,
        sender = "sender-1",
        normalizedSender = "sender-1",
        body = "body $id",
        timestamp = timestamp,
        isRead = true,
        category = category,
        systemSmsId = systemSmsId,
    )

    private val providerDeletes get() = RecordingSmsProvider.deleted

    private suspend fun seed(
        id: Long = 1L,
        category: Category = Category.PERSONAL,
    ) = db.messageDao().insertAll(listOf(message(id, 100L + id, category)))

    @Test
    fun `guard off - the retention purge never deletes the phone's copy and leaves a tombstone`() =
        runBlocking<Unit> {
            // Binned while the guard was on (the phone's copy stayed), then the guard is turned off:
            // the automatic purge still leaves the phone's copy alone.
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)
            keep = false

            val purged = repository.purgeExpiredBin(cutoffMs = Long.MAX_VALUE)

            assertThat(purged).isEqualTo(1)
            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(providerDeletes).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
        }

    @Test
    fun `guard on - the retention purge never deletes the phone's copy and leaves a tombstone`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            repository.purgeExpiredBin(cutoffMs = Long.MAX_VALUE)

            assertThat(providerDeletes).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
        }

    @Test
    fun `guard off - the keep-provider hard delete keeps the phone's copy`() =
        runBlocking<Unit> {
            keep = false
            seed(1L)
            seed(2L)

            repository.deleteMessagesKeepingProvider(listOf(1L))
            assertThat(providerDeletes).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)

            // The by-hand variant still follows the guard (off = deletes).
            repository.deleteMessages(listOf(2L))
            assertThat(providerDeletes).containsExactly(102L)
        }

    @Test
    fun `guard on - the keep-provider hard delete keeps the phone's copy`() =
        runBlocking<Unit> {
            seed()
            repository.deleteMessagesKeepingProvider(listOf(1L))
            assertThat(providerDeletes).isEmpty()
            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
        }

    @Test
    fun `guard off - automatic delete with the bin on rests in the bin and keeps the phone's copy and its claim`() =
        runBlocking<Unit> {
            keep = false
            seed(category = Category.OTP)

            val n = repository.autoDeleteMessages(listOf(1L), toBin = true)

            assertThat(n).isEqualTo(1)
            assertThat(providerDeletes).isEmpty()
            assertThat(repository.observeBin().first().map { it.id }).containsExactly(1L)
            assertThat(db.messageDao().getById(1L)!!.systemSmsId).isEqualTo(101L)
        }

    @Test
    fun `guard off - automatic delete with the bin off is a hard delete that keeps the phone's copy`() =
        runBlocking<Unit> {
            keep = false
            seed()

            repository.autoDeleteMessages(listOf(1L), toBin = false)

            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(providerDeletes).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
        }

    @Test
    fun `guard off - manual clear older codes with the bin on goes to the bin and follows the guard`() =
        runBlocking<Unit> {
            keep = false
            seed(1L, Category.OTP)
            seed(2L, Category.PERSONAL)

            val n = repository.clearOtpOlderThan(cutoffMs = Long.MAX_VALUE, toBin = true)

            assertThat(n).isEqualTo(1)
            assertThat(repository.observeBin().first().map { it.id }).containsExactly(1L)
            assertThat(db.messageDao().getById(2L)).isNotNull()
            // By hand and guard off: the phone's copy goes, like any manual delete.
            assertThat(providerDeletes).containsExactly(101L)
        }

    @Test
    fun `manual clear older codes with the bin off hard-deletes`() =
        runBlocking<Unit> {
            seed(1L, Category.OTP)
            val n = repository.clearOtpOlderThan(cutoffMs = Long.MAX_VALUE, toBin = false)
            assertThat(n).isEqualTo(1)
            assertThat(db.messageDao().getAll()).isEmpty()
        }

    @Test
    fun `restoring from the bin keeps category, manual spam choice and read state`() =
        runBlocking<Unit> {
            val entity =
                message(1L, 101L, Category.SPAM).copy(isRead = false, userCategory = Category.SPAM, userCategoryAt = 5_000L)
            db.messageDao().insertAll(listOf(entity))
            repository.autoDeleteMessages(listOf(1L), toBin = true)

            repository.restoreFromBin(listOf(1L))

            val row = db.messageDao().getById(1L)!!
            assertThat(row.deletedAt).isNull()
            assertThat(row.category).isEqualTo(Category.SPAM)
            assertThat(row.isRead).isFalse()
            assertThat(row.userCategory).isEqualTo(Category.SPAM)
            assertThat(row.userCategoryAt).isEqualTo(5_000L)
        }

    @Test
    fun `guard off - an automatic delete leaves nothing staged, so a restart cannot finish it through the guard path`() =
        runBlocking<Unit> {
            keep = false
            seed(1L, Category.OTP)
            seed(2L, Category.OTP)

            repository.autoDeleteMessages(listOf(1L), toBin = true)
            repository.autoDeleteMessages(listOf(2L), toBin = false)

            // Nothing is owed to the provider: the app-start recovery finds nothing.
            assertThat(db.messageDao().pendingCommitIds()).isEmpty()
            repository.commitAllPendingDeletes(toBin = true)
            repository.commitAllPendingDeletes(toBin = false)

            assertThat(providerDeletes).isEmpty()
            assertThat(db.messageDao().getById(1L)!!.deletedAt).isNotNull()
            assertThat(db.messageDao().getById(1L)!!.providerDeletePending).isFalse()
            assertThat(db.messageDao().getById(2L)).isNull()
        }

    @Test
    fun `only live rows in the window are picked - a restored code outside it stays live`() =
        runBlocking<Unit> {
            db.messageDao().insertAll(
                listOf(
                    message(1L, 101L, Category.OTP, timestamp = 100L),
                    message(2L, 102L, Category.OTP, timestamp = 600L),
                    message(3L, 103L, Category.OTP, timestamp = 2_000L),
                ),
            )
            // Window [500, 1000): only row 2.
            assertThat(db.messageDao().idsOlderThanSince(Category.OTP, 500L, 1_000L)).containsExactly(2L)
            // First run starts at 0.
            assertThat(db.messageDao().idsOlderThanSince(Category.OTP, 0L, 1_000L)).containsExactly(1L, 2L)
        }

    @Test
    fun `guard off - a blocked sender's live message is never deleted from the phone, bin on or off`() =
        runBlocking<Unit> {
            keep = false
            blockedSenders = setOf("SPAMCO")
            for (bin in listOf(true, false)) {
                binEnabled = bin
                repository.ingestIncoming("BX-SPAMCO", "hello $bin", 1_000L, systemSmsId = if (bin) 71L else 72L)
            }
            assertThat(providerDeletes).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isAtLeast(1)
        }

    @Test
    fun `guard off - a blocked sender's imported history is never deleted from the phone, bin on or off`() =
        runBlocking<Unit> {
            keep = false
            blockedSenders = setOf("SPAMCO")
            for (bin in listOf(true, false)) {
                binEnabled = bin
                val id = if (bin) 81L else 82L
                repository.persistImportedPage(
                    listOf(
                        ImportedSmsRow(
                            systemSmsId = id,
                            sender = "BX-SPAMCO",
                            body = "hello $bin",
                            timestampMs = 1_000L,
                            isRead = false,
                            enriched = repository.classify(repository.rulesSnapshot(), "BX-SPAMCO", "hello $bin", 1_000L),
                        ),
                    ),
                )
            }
            assertThat(providerDeletes).isEmpty()
        }
}
