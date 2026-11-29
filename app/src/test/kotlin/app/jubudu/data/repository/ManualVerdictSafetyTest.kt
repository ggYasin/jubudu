package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.BackupManager
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Safety of the manual choice write: concurrent edits are never reverted, sent messages are never
 * marked, accounts follow a spam choice, and the full app backup carries the choice. Robolectric:
 * no JUnit timeout rule, every body is bounded by [guarded]. Fixtures are synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class ManualVerdictSafetyTest {
    private lateinit var db: JubuduDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
        val loader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore)
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = loader,
                json = json,
            )
    }

    @After
    fun tearDown() = db.close()

    private fun guarded(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private val promo = "Mega sale this weekend! Flat 70% off on everything at JUNKCO. Visit our store now."
    private val debit = "Rs.2,500.00 debited from A/c XX1234 on 12-07-26 to VPA shop@upi. Avl Bal Rs.10,000.00"
    private val sender = "VM-JUNKCO-S"

    private suspend fun row(id: Long) = db.messageDao().getById(id)

    @Test
    fun `a concurrent delete is not reverted and the deleted message does not come back`() =
        guarded {
            val a = repository.insertIncoming(sender, promo, 1_000L)
            val b = repository.insertIncoming(sender, promo + " two", 2_000L)
            repository.beforeVerdictWrite = {
                repository.deleteMessages(listOf(a.id))
                repository.beforeVerdictWrite = null
            }
            repository.setVerdict(listOf(a.id, b.id), Category.SPAM)
            val gone = row(a.id)
            assertThat(gone == null || gone.deletedAt != null).isTrue()
            assertThat(gone?.userCategory).isNull()
            assertThat(row(b.id)!!.userCategory).isEqualTo(Category.SPAM)
        }

    @Test
    fun `a concurrent mark-read is not reverted`() =
        guarded {
            val a = repository.insertIncoming(sender, promo, 1_000L)
            assertThat(row(a.id)!!.isRead).isFalse()
            repository.beforeVerdictWrite = {
                val fresh = row(a.id)!!
                db.messageDao().update(fresh.copy(isRead = true, isArchived = true))
                repository.beforeVerdictWrite = null
            }
            repository.markNotSpam(listOf(a.id))
            val after = row(a.id)!!
            assertThat(after.isRead).isTrue()
            assertThat(after.isArchived).isTrue()
            assertThat(after.userCategory).isNotNull()
        }

    @Test
    fun `a body edited meanwhile is left alone`() =
        guarded {
            val a = repository.insertIncoming(sender, promo, 1_000L)
            repository.beforeVerdictWrite = {
                db.messageDao().update(row(a.id)!!.copy(body = "something else entirely"))
                repository.beforeVerdictWrite = null
            }
            repository.setVerdict(listOf(a.id), Category.SPAM)
            assertThat(row(a.id)!!.userCategory).isNull()
        }

    @Test
    fun `sent messages are never marked and never listed`() =
        guarded {
            val received = repository.insertIncoming(sender, promo, 1_000L)
            val sent =
                db.messageDao().insert(
                    MessageEntity(
                        threadId = received.threadId,
                        sender = sender,
                        normalizedSender = received.normalizedSender,
                        body = "my own words",
                        timestamp = 3_000L,
                        category = Category.PERSONAL,
                        isOutgoing = true,
                    ),
                )
            val ids = repository.messageIdsInThreads(listOf(received.threadId))
            assertThat(ids).containsExactly(received.id)

            // Even when a caller hands the sent id over directly, it is skipped.
            repository.setVerdict(listOf(received.id, sent), Category.SPAM)
            assertThat(row(sent)!!.userCategory).isNull()
            assertThat(row(sent)!!.category).isEqualTo(Category.PERSONAL)
            repository.markNotSpam(listOf(sent))
            assertThat(row(sent)!!.userCategory).isNull()
            assertThat(repository.verdictChoices(listOf(received.id, sent)).keys).containsExactly(received.id)
        }

    @Test
    fun `a spam choice removes the account its message created and clearing derives it again`() =
        guarded {
            val m = repository.insertIncoming("VM-HDFCBK-S", debit, 1_000L)
            assertThat(db.transactionDao().getAll().map { it.rawSmsId }).contains(m.id)
            val accountsBefore = db.accountDao().getAll()
            assertThat(accountsBefore).isNotEmpty()

            repository.setVerdict(listOf(m.id), Category.SPAM)
            assertThat(db.transactionDao().getAll()).isEmpty()
            assertThat(db.accountDao().getAll()).isEmpty()

            repository.setVerdict(listOf(m.id), null)
            assertThat(db.transactionDao().getAll().map { it.rawSmsId }).contains(m.id)
            assertThat(db.accountDao().getAll()).isNotEmpty()
        }

    @Test
    fun `the full app backup round trip keeps the choice and an old file still imports`() =
        guarded {
            val m = repository.insertIncoming(sender, promo, 1_000L)
            repository.setVerdict(listOf(m.id), Category.SPAM)
            val at = row(m.id)!!.userCategoryAt
            val bytes = ByteArrayOutputStream().also { BackupManager(db, json).exportTo(it) }.toByteArray()

            val context = ApplicationProvider.getApplicationContext<Context>()
            val target =
                Room
                    .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                BackupManager(target, json).importFrom(ByteArrayInputStream(bytes))
                val restored = target.messageDao().getAll().single()
                assertThat(restored.userCategory).isEqualTo(Category.SPAM)
                assertThat(restored.userCategoryAt).isEqualTo(at)

                // An old file (no choice fields) imports with no choice.
                val stripped = String(bytes).replace(Regex("\"userCategory\":\"SPAM\",?"), "")
                val old = stripped.replace(Regex("\"userCategoryAt\":\\d+,?"), "")
                val target2 =
                    Room
                        .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                        .allowMainThreadQueries()
                        .build()
                try {
                    BackupManager(target2, json).importFrom(ByteArrayInputStream(old.toByteArray()))
                    val oldRows = target2.messageDao().getAll()
                    assertThat(oldRows.single().userCategory).isNull()
                } finally {
                    target2.close()
                }
            } finally {
                target.close()
            }
        }
}
