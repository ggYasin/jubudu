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
 * The delete guard end to end: the repository wired to a REAL
 * [TelephonyWriter] (Jubudu holding the SMS role) over a recording stand-in
 * for the phone's SMS store. Guard on -> every delete path leaves the store
 * untouched and binned rows keep their provider claim (no resurrection, no
 * duplicate on restore); guard off -> the provider deletes happen as before.
 */
@RunWith(RobolectricTestRunner::class)
class DeleteGuardTest {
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
        systemSmsId: Long = 100L + id,
        category: Category = Category.PERSONAL,
    ) = db.messageDao().insertAll(listOf(message(id, systemSmsId, category)))

    // region guard on

    @Test
    fun `guard on - UI delete committed to the bin leaves the store untouched and keeps the claim`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            assertThat(providerDeletes).isEmpty()
            assertThat(repository.observeBin().first().map { it.id }).containsExactly(1L)
            val row = db.messageDao().getById(1L)!!
            assertThat(row.systemSmsId).isEqualTo(101L)
            assertThat(row.providerDeletePending).isFalse()
        }

    @Test
    fun `guard on - a binned message is not resurrected by a later import of its provider row`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            val page =
                listOf(
                    ImportedSmsRow(
                        systemSmsId = 101L,
                        sender = "sender-1",
                        body = "body 1",
                        timestampMs = 1L,
                        isRead = true,
                        enriched = null,
                    ),
                )
            val inserted = repository.persistImportedPage(page)

            assertThat(inserted).isEmpty()
            assertThat(db.messageDao().getAll()).hasSize(1)
            assertThat(repository.observeInbox(null, false).first()).isEmpty()
        }

    @Test
    fun `guard on - restoring from the bin does not insert a duplicate into the store`() =
        runBlocking<Unit> {
            seed()
            RecordingSmsProvider.rows[101L] = "body 1" to 1L
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            val result = repository.restoreFromBin(listOf(1L))

            assertThat(RecordingSmsProvider.inserts).isEmpty()
            assertThat(result.restored).isEqualTo(1)
            assertThat(result.fullyReinserted).isTrue()
            assertThat(db.messageDao().getById(1L)?.systemSmsId).isEqualTo(101L)
            assertThat(repository.observeInbox(null, false).first().map { it.id }).containsExactly(1L)
        }

    @Test
    fun `guard on - restore re-inserts when another app deleted the kept store copy`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)
            // The kept provider row is gone (deleted elsewhere): nothing in rows.

            val result = repository.restoreFromBin(listOf(1L))

            assertThat(RecordingSmsProvider.inserts).hasSize(1)
            assertThat(result.fullyReinserted).isTrue()
            assertThat(db.messageDao().getById(1L)?.systemSmsId).isEqualTo(900L)
        }

    @Test
    fun `guard flipping off between commit and restore does not change a kept claim`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)
            keep = false
            RecordingSmsProvider.rows[101L] = "body 1" to 1L

            repository.restoreFromBin(listOf(1L))

            assertThat(RecordingSmsProvider.inserts).isEmpty()
            assertThat(db.messageDao().getById(1L)?.systemSmsId).isEqualTo(101L)
        }

    @Test
    fun `guard on - UI delete with the bin off removes the row but not the store copy`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = false)

            assertThat(providerDeletes).isEmpty()
            assertThat(db.messageDao().getAll()).isEmpty()
        }

    @Test
    fun `guard on - delete forever, empty bin and purge never touch the store`() =
        runBlocking<Unit> {
            seed(1L)
            seed(2L)
            seed(3L)
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L, 2L, 3L)), toBin = true)

            repository.deleteForever(listOf(1L))
            repository.deleteForever(repository.binMessageIds().filter { it == 2L })
            val purged = repository.purgeExpiredBin(cutoffMs = Long.MAX_VALUE)

            assertThat(purged).isEqualTo(1)
            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(providerDeletes).isEmpty()
        }

    @Test
    fun `guard on - deleting threads and old codes never touches the store`() =
        runBlocking<Unit> {
            seed(1L)
            seed(2L, category = Category.OTP)
            repository.deleteOtpOlderThan(cutoffMs = Long.MAX_VALUE)
            repository.deleteThreads(listOf(1L))

            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(providerDeletes).isEmpty()
        }

    @Test
    fun `guard on - a blocked sender's message is binned without touching the store and is not re-added`() =
        runBlocking<Unit> {
            blockedSenders = setOf("SPAMCO")

            val first = repository.ingestIncoming("BX-SPAMCO", "hello", 1_000L, systemSmsId = 42L)
            val again = repository.ingestIncoming("BX-SPAMCO", "hello", 1_000L, systemSmsId = 42L)

            assertThat(providerDeletes).isEmpty()
            assertThat(db.messageDao().getAll()).hasSize(1)
            assertThat(db.messageDao().getById(first.entity.id)?.systemSmsId).isEqualTo(42L)
            assertThat(again.entity.id).isEqualTo(first.entity.id)
        }

    @Test
    fun `guard on - a blocked sender with the bin off is dropped from Jubudu only`() =
        runBlocking<Unit> {
            blockedSenders = setOf("SPAMCO")
            binEnabled = false

            repository.ingestIncoming("BX-SPAMCO", "hello", 1_000L, systemSmsId = 43L)

            assertThat(providerDeletes).isEmpty()
            assertThat(db.messageDao().getAll()).isEmpty()
        }

    // endregion

    // region guard off: behaviour as before

    @Test
    fun `guard off - commit to the bin deletes the store copy and releases the claim`() =
        runBlocking<Unit> {
            keep = false
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            assertThat(providerDeletes).containsExactly(101L)
            assertThat(db.messageDao().getById(1L)?.systemSmsId).isNull()
        }

    @Test
    fun `guard off - restore re-inserts into the store as before`() =
        runBlocking<Unit> {
            keep = false
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            repository.restoreFromBin(listOf(1L))

            assertThat(RecordingSmsProvider.inserts).hasSize(1)
        }

    @Test
    fun `guard off - hard delete and manual old-code clean-up delete from the store, a blocked sender does not`() =
        runBlocking<Unit> {
            keep = false
            seed(1L)
            seed(2L, category = Category.OTP)
            blockedSenders = setOf("SPAMCO")

            repository.deleteForever(listOf(1L))
            repository.deleteOtpOlderThan(cutoffMs = Long.MAX_VALUE)
            repository.ingestIncoming("BX-SPAMCO", "hello", 1_000L, systemSmsId = 42L)

            // The blocked sender's message is an AUTOMATIC drop: the phone's copy (42) is never deleted.
            assertThat(providerDeletes).containsExactly(101L, 102L)
        }

    // endregion

    // region tombstones: hard deletes that leave the store copy must not come back

    private fun providerRow(
        systemSmsId: Long,
        n: Long = systemSmsId - 100L,
        body: String = "body $n",
        timestampMs: Long = n,
        sender: String = "sender-1",
    ) = ImportedSmsRow(
        systemSmsId = systemSmsId,
        sender = sender,
        body = body,
        timestampMs = timestampMs,
        isRead = true,
        enriched = null,
    )

    /** The catch-up import writes pages through persistImportedPage; a resurrected row would be returned (and notified). */
    private suspend fun assertNotResurrected(systemSmsId: Long) {
        val inserted = repository.persistImportedPage(listOf(providerRow(systemSmsId)))
        assertThat(inserted).isEmpty() // nothing fresh -> no new-message notification
        assertThat(db.messageDao().getAll()).isEmpty()
        assertThat(repository.observeInbox(null, false).first()).isEmpty()
    }

    @Test
    fun `guard on - bin off delete does not come back through the import`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = false)
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
            assertNotResurrected(101L)
        }

    @Test
    fun `guard on - delete forever does not come back through the import`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)
            repository.deleteForever(listOf(1L))
            assertNotResurrected(101L)
        }

    @Test
    fun `guard on - empty bin does not come back through the import`() =
        runBlocking<Unit> {
            seed(1L)
            seed(2L)
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L, 2L)), toBin = true)
            repository.deleteForever(repository.binMessageIds())
            assertNotResurrected(101L)
            assertNotResurrected(102L)
        }

    @Test
    fun `guard on - retention purge does not come back through the import`() =
        runBlocking<Unit> {
            seed()
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)
            repository.purgeExpiredBin(cutoffMs = Long.MAX_VALUE)
            assertNotResurrected(101L)
        }

    @Test
    fun `guard on - deleting a conversation does not come back through the import`() =
        runBlocking<Unit> {
            seed()
            repository.deleteThreads(listOf(1L))
            assertNotResurrected(101L)
        }

    @Test
    fun `guard on - clearing old codes does not come back through the import`() =
        runBlocking<Unit> {
            seed(category = Category.OTP)
            repository.deleteOtpOlderThan(cutoffMs = Long.MAX_VALUE)
            assertNotResurrected(101L)
        }

    @Test
    fun `guard on - code auto-delete worker path (repository hard delete) does not come back`() =
        runBlocking<Unit> {
            seed(category = Category.OTP)
            // OtpAutoDeleteWorker hands the stale ids to MessageRepository.deleteMessages.
            repository.deleteMessages(db.messageDao().messagesOlderThan(Category.OTP, Long.MAX_VALUE).map { it.id })
            assertNotResurrected(101L)
        }

    @Test
    fun `guard on - blocked sender with the bin off does not come back through the import`() =
        runBlocking<Unit> {
            blockedSenders = setOf("SPAMCO")
            binEnabled = false
            val inserted = repository.persistImportedPage(listOf(providerRow(143L, 43L, "hello", 1_000L, "BX-SPAMCO")))
            assertThat(inserted).isEmpty()
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)

            val again = repository.persistImportedPage(listOf(providerRow(143L, 43L, "hello", 1_000L, "BX-SPAMCO")))
            assertThat(again).isEmpty()
            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(providerDeletes).isEmpty()
        }

    @Test
    fun `guard on - a different message reusing the deleted id is imported and the stale tombstone goes`() =
        runBlocking<Unit> {
            seed()
            repository.deleteThreads(listOf(1L))

            val inserted = repository.persistImportedPage(listOf(providerRow(101L, body = "another text", timestampMs = 5_000L)))

            assertThat(inserted.map { it.body }).containsExactly("another text")
            assertThat(db.providerTombstoneDao().count()).isEqualTo(0)
        }

    @Test
    fun `guard on - a live message reusing the deleted id is stored and clears the tombstone`() =
        runBlocking<Unit> {
            seed()
            repository.deleteThreads(listOf(1L))

            val live = repository.ingestIncoming("sender-2", "fresh arrival", 9_000L, systemSmsId = 101L)

            assertThat(live.duplicate).isFalse()
            assertThat(db.messageDao().getAll().map { it.body }).containsExactly("fresh arrival")
            assertThat(db.providerTombstoneDao().count()).isEqualTo(0)
        }

    @Test
    fun `guard on - the gap probe maximum counts tombstones`() =
        runBlocking<Unit> {
            seed(1L)
            seed(2L)
            repository.deleteThreads(listOf(1L))

            // The newest provider row (102) is gone from Room but must still be the probe's local maximum.
            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(db.messageDao().maxSystemSmsId()).isEqualTo(102L)
        }

    @Test
    fun `guard off - a hard delete leaves no tombstone and the store row is deleted`() =
        runBlocking<Unit> {
            keep = false
            seed()
            repository.deleteForever(listOf(1L))
            repository.deleteThreads(listOf(1L))

            assertThat(providerDeletes).containsExactly(101L)
            assertThat(db.providerTombstoneDao().count()).isEqualTo(0)
            assertThat(db.messageDao().maxSystemSmsId()).isNull()
        }

    @Test
    fun `tombstones survive turning the guard off, and the import still skips them`() =
        runBlocking<Unit> {
            seed()
            repository.deleteThreads(listOf(1L))
            keep = false

            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
            assertNotResurrected(101L)
            keep = true
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
        }

    // endregion

    private suspend fun importMms(
        id: Long,
        body: String = "pic",
        ts: Long = 1_700_000_000_000L,
        dateKnown: Boolean = true,
    ) = repository.insertImportedMms(
        systemMmsId = id,
        address = "+10000000013",
        isOutgoing = false,
        body = body,
        timestampMs = ts,
        dateSentMs = null,
        isRead = true,
        providerThreadId = null,
        subscriptionId = null,
        recipients = emptyList(),
        attachments = emptyList(),
        dateKnown = dateKnown,
    )

    @Test
    fun `an imported MMS deleted with the bin off is tombstoned and does not come back whatever its text`() =
        runBlocking<Unit> {
            val row = importMms(7L)!!
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(row.id)), toBin = false)

            assertThat(db.providerMmsTombstoneDao().byIds(listOf(7L))).hasSize(1)
            assertThat(importMms(7L, body = "partial")).isNull()
            assertThat(importMms(7L, body = "")).isNull()
            assertThat(db.messageDao().getAll()).isEmpty()
        }

    @Test
    fun `an MMS tombstone matches an unknown provider date and is replaced by a different date`() =
        runBlocking<Unit> {
            val row = importMms(8L)!!
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(row.id)), toBin = false)

            assertThat(importMms(8L, ts = 5_000_000_000_000L, dateKnown = false)).isNull()
            assertThat(importMms(8L, ts = 1_700_000_999_000L)).isNotNull()
            assertThat(db.providerMmsTombstoneDao().byIds(listOf(8L))).isEmpty()
        }

    @Test
    fun `an MMS with a negative synthetic id gets no tombstone`() =
        runBlocking<Unit> {
            val row = importMms(-3L)!!
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(row.id)), toBin = false)

            assertThat(db.providerMmsTombstoneDao().byIds(listOf(-3L))).isEmpty()
        }

    @Test
    fun `tombstone timestamps compare equal in seconds and milliseconds`() {
        assertThat(ProviderTombstones.sameSms(1_700_000_000_000L, ProviderTombstones.bodyHash("a"), "a", 1_700_000_000L)).isTrue()
        assertThat(ProviderTombstones.sameMms(1_700_000_000_000L, 1_700_000_000L)).isTrue()
        assertThat(ProviderTombstones.sameMms(1_700_000_000_000L, 1_700_000_001L)).isFalse()
        assertThat(ProviderTombstones.sameMms(1_700_000_000_000L, 0L)).isTrue()
    }
}
