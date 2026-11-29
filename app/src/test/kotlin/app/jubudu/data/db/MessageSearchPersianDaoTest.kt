package app.jubudu.data.db

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.repository.SearchQueryFormat
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Persian-aware search through both FTS indexes. Messages are invented. */
@RunWith(RobolectricTestRunner::class)
class MessageSearchPersianDaoTest {
    private lateinit var db: JubuduDatabase
    private lateinit var dao: MessageDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
        dao = db.messageDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun add(
        id: Long,
        body: String,
    ) {
        dao.insert(
            MessageEntity(
                id = id,
                threadId = id,
                sender = "S$id",
                normalizedSender = "S$id",
                body = body,
                searchBody = searchBodyFor(body),
                timestamp = id,
                category = Category.PERSONAL,
            ),
        )
    }

    private suspend fun hits(query: String): List<Long> {
        val match = SearchQueryFormat.toFtsMatch(query) ?: return emptyList()
        val result =
            dao.pagingSearch(match, null, null).load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 50, placeholdersEnabled = false),
            )
        return (result as PagingSource.LoadResult.Page).data.map { it.id }.sorted()
    }

    @Test
    fun `arabic and persian yeh and kaf find each other`() =
        runBlocking<Unit> {
            add(1, "كتاب جدید") // Arabic kaf
            add(2, "کتاب قدیمی") // Persian kaf
            add(3, "ایران يك") // Arabic yeh + kaf
            add(4, "unrelated")
            assertThat(hits("کتاب")).containsExactly(1L, 2L)
            assertThat(hits("كتاب")).containsExactly(1L, 2L)
            assertThat(hits("ایران")).containsExactly(3L)
            assertThat(hits("ايران")).containsExactly(3L)
        }

    @Test
    fun `zwnj in body or query does not matter`() =
        runBlocking<Unit> {
            add(1, "می‌خواهم بروم")
            add(2, "می خواهم بروم")
            assertThat(hits("می‌خواهم")).containsExactly(1L, 2L)
            assertThat(hits("می خواهم")).containsExactly(1L, 2L)
        }

    @Test
    fun `persian and ascii digits match each other`() =
        runBlocking<Unit> {
            add(1, "کد شما ۴۸۲۹۱۰ است")
            add(2, "code 482910")
            add(3, "code ٤٨٢٩١٠")
            assertThat(hits("482910")).containsExactly(1L, 2L, 3L)
            assertThat(hits("۴۸۲۹۱۰")).containsExactly(1L, 2L, 3L)
        }

    @Test
    fun `arabic punctuation next to a word does not hide it`() =
        runBlocking<Unit> {
            add(1, "سلام، دوست من؟")
            add(2, "«تخفیف» ویژه!")
            assertThat(hits("سلام")).containsExactly(1L)
            assertThat(hits("دوست")).containsExactly(1L)
            assertThat(hits("تخفیف")).containsExactly(2L)
            assertThat(hits("سلام،")).containsExactly(1L)
        }

    @Test
    fun `plain ascii search still works and is case insensitive`() =
        runBlocking<Unit> {
            add(1, "Salary credited.")
            assertThat(hits("sal")).containsExactly(1L)
            assertThat(hits("SALARY")).containsExactly(1L)
        }
}
