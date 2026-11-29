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

/** F19: [MessageRepositoryImpl.markCategoryRead] reuses the thread-level read path (provider + notifications). */
@RunWith(RobolectricTestRunner::class)
class CategoryMarkReadRepositoryTest {
    private lateinit var db: JubuduDatabase
    private lateinit var repo: MessageRepositoryImpl
    private val providerCalls = mutableListOf<Pair<List<Long>, Boolean>>()
    private val canceledMessages = mutableListOf<List<Long>>()
    private val canceledThreads = mutableListOf<List<Long>>()

    private object NoopDataStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val json = Json { ignoreUnknownKeys = true }
        repo =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopDataStore),
                json = json,
                systemSmsReadWriter =
                    SystemSmsReadWriter { ids, read -> providerCalls += ids.sorted() to read },
                readNotificationCanceler =
                    object : ReadNotificationCanceler {
                        override fun cancelFor(messageIds: List<Long>) {
                            canceledMessages += messageIds.sorted()
                        }

                        override fun cancelThreads(threadIds: List<Long>) {
                            canceledThreads += threadIds.sorted()
                        }
                    },
            )
    }

    @After
    fun tearDown() = db.close()

    private fun message(
        id: Long,
        threadId: Long,
        category: Category,
        read: Boolean = false,
    ) = MessageEntity(
        id = id,
        threadId = threadId,
        sender = "s$threadId",
        normalizedSender = "s$threadId",
        body = "b$id",
        timestamp = id,
        isRead = read,
        category = category,
        systemSmsId = 1000 + id,
    )

    @Test
    fun `markCategoryRead syncs the provider, cancels notifications and zeroes the badge`() =
        runBlocking<Unit> {
            db.messageDao().insert(message(1, 1, Category.PROMOTIONAL))
            db.messageDao().insert(message(2, 2, Category.PROMOTIONAL))
            db.messageDao().insert(message(3, 3, Category.IMPORTANT))

            assertThat(repo.unreadConversationCount(Category.PROMOTIONAL)).isEqualTo(2)
            val marked = repo.markCategoryRead(Category.PROMOTIONAL)

            assertThat(marked).isEqualTo(2)
            assertThat(providerCalls).containsExactly(listOf(1001L, 1002L) to true)
            assertThat(canceledMessages.flatten()).containsExactly(1L, 2L)
            assertThat(canceledThreads.flatten()).containsExactly(1L, 2L)
            val counts = repo.observeUnreadCounts().first().associate { it.category to it.count }
            assertThat(counts[Category.PROMOTIONAL] ?: 0).isEqualTo(0)
            assertThat(counts[Category.IMPORTANT]).isEqualTo(1)
            assertThat(repo.unreadConversationCount(Category.PROMOTIONAL)).isEqualTo(0)
        }

    @Test
    fun `thousands of conversations are marked in one call`() =
        runBlocking<Unit> {
            val n = 3000L
            db.messageDao().insertAll((1..n).map { message(it, it, Category.PROMOTIONAL) })

            assertThat(repo.markCategoryRead(Category.PROMOTIONAL)).isEqualTo(n.toInt())

            assertThat(providerCalls.sumOf { it.first.size }).isEqualTo(n.toInt())
            assertThat(repo.unreadConversationCount(null)).isEqualTo(0)
        }

    @Test
    fun `nothing unread is a no-op that never touches the provider`() =
        runBlocking<Unit> {
            db.messageDao().insert(message(1, 1, Category.PERSONAL, read = true))

            assertThat(repo.markCategoryRead(Category.PERSONAL)).isEqualTo(0)
            assertThat(providerCalls).isEmpty()
        }
}
