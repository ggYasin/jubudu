package app.jubudu.data.repository

import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The delete guard end to end: the repository wired to a REAL
 * [TelephonyWriter] (Jubudu holding the SMS role) over a recording stand-in
 * for the phone's SMS store. Guard on -> every delete path leaves the store
 * untouched and binned rows keep their provider claim (no resurrection, no
 * duplicate on restore); guard off -> the provider deletes happen as before.
 */
@RunWith(RobolectricTestRunner::class)
class DeleteGuardTest {
    /** Stand-in for `content://sms`: records every delete and insert it receives. */
    class RecordingSmsProvider : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            inserts++
            return Uri.parse("content://sms/inbox/777")
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleted += selectionArgs.orEmpty().map(String::toLong)
            return selectionArgs?.size ?: 0
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            val deleted = mutableListOf<Long>()
            var inserts = 0
        }
    }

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
        RecordingSmsProvider.deleted.clear()
        RecordingSmsProvider.inserts = 0
        Robolectric.setupContentProvider(RecordingSmsProvider::class.java, "sms")
        val roles = shadowOf(context.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_SMS)
        roles.addHeldRole(RoleManager.ROLE_SMS)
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
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(1L)), toBin = true)

            val result = repository.restoreFromBin(listOf(1L))

            assertThat(RecordingSmsProvider.inserts).isEqualTo(0)
            assertThat(result.restored).isEqualTo(1)
            assertThat(result.fullyReinserted).isTrue()
            assertThat(db.messageDao().getById(1L)?.systemSmsId).isEqualTo(101L)
            assertThat(repository.observeInbox(null, false).first().map { it.id }).containsExactly(1L)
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

            assertThat(RecordingSmsProvider.inserts).isEqualTo(1)
        }

    @Test
    fun `guard off - hard delete, blocked sender and old codes delete from the store`() =
        runBlocking<Unit> {
            keep = false
            seed(1L)
            seed(2L, category = Category.OTP)
            blockedSenders = setOf("SPAMCO")

            repository.deleteForever(listOf(1L))
            repository.deleteOtpOlderThan(cutoffMs = Long.MAX_VALUE)
            repository.ingestIncoming("BX-SPAMCO", "hello", 1_000L, systemSmsId = 42L)

            assertThat(providerDeletes).containsExactly(101L, 102L, 42L)
        }

    // endregion
}
