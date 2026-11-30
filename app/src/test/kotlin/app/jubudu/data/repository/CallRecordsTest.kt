package app.jubudu.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.CallRecordDao
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** F12 part 2: call records are derived per notice, idempotently, and shown only in a caller's existing conversation. */
@RunWith(RobolectricTestRunner::class)
class CallRecordsTest {
    private lateinit var db: JubuduDatabase
    private lateinit var dao: CallRecordDao

    private val caller = "+989000000001"
    private val callerKey = SenderNormalizer.normalize(caller)

    private fun notice(vararg calls: Triple<String, String, String>) =
        calls.joinToString(" ") { (time, n, number) ->
            "شما در تاریخ 10/08/1405 $time تعداد $n تماس از $number داشته اید."
        } + "  my.irancell.ir/x"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
        dao = db.callRecordDao()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun message(
        thread: Long,
        sender: String,
        body: String,
        ts: Long,
    ): Long =
        db.messageDao().insert(
            MessageEntity(
                threadId = thread,
                sender = sender,
                normalizedSender = SenderNormalizer.normalize(sender),
                body = body,
                timestamp = ts,
                category = Category.PERSONAL,
            ),
        )

    @Test
    fun derivationIsIdempotentPerSourceMessage() =
        runBlocking {
            val body = notice(Triple("18:57", "1", caller), Triple("18:58", "2", caller))
            val id = message(1, "TESTOPER", body, 10)
            repeat(3) { CallRecordDeriver.derive(dao, id, body, "TESTOPER") }
            assertThat(dao.forSource(id)).hasSize(2)
            assertThat(dao.count()).isEqualTo(2)
            CallRecordDeriver.derive(dao, id, body, "TESTOPER", active = false)
            assertThat(dao.count()).isEqualTo(0)
        }

    @Test
    fun noticeFromTheCallerItselfWritesNoRecord() {
        val body = notice(Triple("18:57", "1", caller))
        assertThat(CallRecordDeriver.recordsFor(1, body, callerKey)).isEmpty()
        assertThat(CallRecordDeriver.recordsFor(1, body, "TESTOPER")).hasSize(1)
    }

    @Test
    fun rowsOnlyInAnExistingConversationOfTheCaller() =
        runBlocking {
            val body = notice(Triple("18:57", "1", caller))
            val src = message(1, "TESTOPER", body, 10)
            CallRecordDeriver.derive(dao, src, body, "TESTOPER")
            // No conversation with the caller yet: nothing to show, and no thread is created.
            assertThat(dao.senderKeysOfThread(2)).isEmpty()
            assertThat(dao.existingThreadFor(callerKey, 1)).isNull()
            message(2, caller, "hi", 20)
            assertThat(dao.existingThreadFor(callerKey, 1)).isEqualTo(2)
            assertThat(dao.rowsForThread(2, dao.senderKeysOfThread(2))).hasSize(1)
            // The operator's own conversation keeps the part-1 display: no rows there.
            assertThat(dao.rowsForThread(1, dao.senderKeysOfThread(1))).isEmpty()
        }

    @Test
    fun deletedSourceNoticeShowsNoRow() =
        runBlocking {
            val body = notice(Triple("18:57", "1", caller))
            val src = message(1, "TESTOPER", body, 10)
            message(2, caller, "hi", 20)
            CallRecordDeriver.derive(dao, src, body, "TESTOPER")
            db.openHelper.writableDatabase.execSQL("UPDATE messages SET deletedAt = 5 WHERE id = $src")
            assertThat(dao.rowsForThread(2, listOf(callerKey))).isEmpty()
        }
}
