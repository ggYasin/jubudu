package app.jubudu.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * F19: the conversations a pill's "Mark all as read" targets are exactly the
 * ones the pill LISTS (latest live message carries the category, not
 * archived) that still hold an unread live message.
 */
@RunWith(RobolectricTestRunner::class)
class CategoryMarkReadDaoTest {
    private lateinit var db: JubuduDatabase
    private lateinit var dao: MessageDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.messageDao()
    }

    @After
    fun tearDown() = db.close()

    private fun message(
        id: Long,
        threadId: Long,
        category: Category,
        read: Boolean = false,
        archived: Boolean = false,
        deletedAt: Long? = null,
    ) = MessageEntity(
        id = id,
        threadId = threadId,
        sender = "s$threadId",
        normalizedSender = "s$threadId",
        body = "body $id",
        timestamp = id,
        isRead = read,
        isArchived = archived,
        category = category,
        deletedAt = deletedAt,
    )

    @Test
    fun `mixed categories - each pill gets only its own unread conversations`() =
        runBlocking<Unit> {
            dao.insert(message(1, 1, Category.IMPORTANT))
            dao.insert(message(2, 2, Category.PROMOTIONAL))
            dao.insert(message(3, 3, Category.PROMOTIONAL, read = true))
            dao.insert(message(4, 4, Category.PROMOTIONAL))

            assertThat(dao.unreadThreadIdsListedUnder(Category.PROMOTIONAL)).containsExactly(2L, 4L)
            assertThat(dao.unreadThreadIdsListedUnder(Category.IMPORTANT)).containsExactly(1L)
            assertThat(dao.unreadThreadIdsListedUnder(Category.OTP)).isEmpty()
            assertThat(dao.unreadThreadIdsListedUnder(null)).containsExactly(1L, 2L, 4L)
        }

    @Test
    fun `an archived conversation is not listed so it is not targeted`() =
        runBlocking<Unit> {
            dao.insert(message(1, 1, Category.PERSONAL, archived = true))
            dao.insert(message(2, 2, Category.PERSONAL))

            assertThat(dao.unreadThreadIdsListedUnder(Category.PERSONAL)).containsExactly(2L)
            assertThat(dao.unreadThreadIdsListedUnder(null)).containsExactly(2L)
        }

    @Test
    fun `a binned message neither represents a conversation nor counts as unread`() =
        runBlocking<Unit> {
            // Thread 1: newest message is binned, so the PERSONAL one represents it - and it is read.
            dao.insert(message(1, 1, Category.PERSONAL, read = true))
            dao.insert(message(2, 1, Category.PROMOTIONAL, deletedAt = 99))
            // Thread 2: only its binned message is unread.
            dao.insert(message(3, 2, Category.PERSONAL, read = true))
            dao.insert(message(4, 2, Category.PERSONAL, deletedAt = 99))

            assertThat(dao.unreadThreadIdsListedUnder(Category.PERSONAL)).isEmpty()
            assertThat(dao.unreadThreadIdsListedUnder(Category.PROMOTIONAL)).isEmpty()
        }

    @Test
    fun `listing follows the LATEST message category, not older ones`() =
        runBlocking<Unit> {
            // Older message was PROMOTIONAL, newest is PERSONAL: listed under PERSONAL only.
            dao.insert(message(1, 1, Category.PROMOTIONAL))
            dao.insert(message(2, 1, Category.PERSONAL))

            assertThat(dao.unreadThreadIdsListedUnder(Category.PERSONAL)).containsExactly(1L)
            assertThat(dao.unreadThreadIdsListedUnder(Category.PROMOTIONAL)).isEmpty()
        }

    @Test
    fun `unread only in older messages is still targeted`() =
        runBlocking<Unit> {
            // Newest is read (badge shows 0) but an older message is unread.
            dao.insert(message(1, 1, Category.IMPORTANT))
            dao.insert(message(2, 1, Category.IMPORTANT, read = true))

            assertThat(dao.unreadThreadIdsListedUnder(Category.IMPORTANT)).containsExactly(1L)
        }

    @Test
    fun `a mixed thread - old archived unread plus a new live message - is targeted and only live unread ids are returned`() =
        runBlocking<Unit> {
            dao.insert(message(1, 1, Category.PERSONAL, archived = true))
            dao.insert(message(2, 1, Category.PERSONAL))

            assertThat(dao.unreadThreadIdsListedUnder(Category.PERSONAL)).containsExactly(1L)
            assertThat(dao.unreadLiveMessageIdsInThreads(listOf(1L))).containsExactly(2L)
        }

    @Test
    fun `marking the selected threads zeroes the pill badge`() =
        runBlocking<Unit> {
            dao.insert(message(1, 1, Category.PROMOTIONAL))
            dao.insert(message(2, 2, Category.PROMOTIONAL))
            dao.insert(message(3, 3, Category.IMPORTANT))

            dao.setReadForThreads(dao.unreadThreadIdsListedUnder(Category.PROMOTIONAL), read = true)

            val counts = dao.observeUnreadCountsOnce().associate { it.category to it.count }
            assertThat(counts[Category.PROMOTIONAL] ?: 0).isEqualTo(0)
            assertThat(counts[Category.IMPORTANT]).isEqualTo(1)
        }

    private suspend fun MessageDao.observeUnreadCountsOnce() = observeUnreadCounts().first()
}
