package app.jubudu.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The indexed re-key statement (`WHERE normalizedSender = old AND sender = ?`) must leave exactly
 * the state the original per-sender scan (`WHERE sender = ?`) left, on a generated database with
 * many senders in both number forms, drafts and pins. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
class ThreadRekeyerEquivalenceTest {
    private lateinit var scanDb: JubuduDatabase
    private lateinit var indexedDb: JubuduDatabase

    @Before
    fun setUp() {
        SenderNormalizer.defaultRegion = "IR"
        val context = ApplicationProvider.getApplicationContext<Context>()
        scanDb = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
        indexedDb = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        SenderNormalizer.defaultRegion = null
        scanDb.close()
        indexedDb.close()
    }

    private fun populate(db: SupportSQLiteDatabase) {
        var thread = 1L
        var time = 1L

        fun insert(
            threadId: Long,
            sender: String,
            oldKey: String,
        ) {
            db.execSQL(
                "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                    "VALUES (?, ?, ?, 'x', ?, 'PERSONAL')",
                arrayOf<Any?>(threadId, sender, oldKey, time++),
            )
        }
        for (n in 0 until PEOPLE) {
            val national = "9${"%09d".format(n * 7919L % 1_000_000_000L)}"
            // Both spellings of one person, in separate threads, under the pre-v25 keys.
            insert(thread, "+98$national", national)
            insert(thread, "+98$national", national)
            thread++
            insert(thread, "0$national", "0$national")
            insert(thread, "0$national", "0$national")
            // The same sender with an inconsistent stored key (one row already new).
            insert(thread, "0$national", national)
            thread++
            if (n % 5 == 0) {
                db.execSQL("INSERT INTO drafts (threadId, text, updatedAt) VALUES (?, ?, ?)", arrayOf<Any?>(thread - 2, "a$n", n.toLong()))
                db.execSQL("INSERT INTO drafts (threadId, text, updatedAt) VALUES (?, ?, ?)", arrayOf<Any?>(thread - 1, "b$n", n + 1L))
            }
            if (n % 7 == 0) {
                db.execSQL("INSERT INTO thread_pins (normalizedSender, pinnedAt) VALUES (?, ?)", arrayOf<Any?>("0$national", n.toLong()))
            }
        }
        // Senders that must not move.
        for (n in 0 until 20) {
            insert(thread++, "SHOP$n", "SHOP$n")
            insert(thread++, "1000$n", "1000$n")
        }
    }

    private fun dump(db: SupportSQLiteDatabase): List<String> {
        val out = ArrayList<String>()
        db.query("SELECT id, threadId, sender, normalizedSender FROM messages ORDER BY id").use {
            while (it.moveToNext()) out += "m ${it.getLong(0)} ${it.getLong(1)} ${it.getString(2)} ${it.getString(3)}"
        }
        db.query("SELECT threadId, text, updatedAt FROM drafts ORDER BY threadId").use {
            while (it.moveToNext()) out += "d ${it.getLong(0)} ${it.getString(1)} ${it.getLong(2)}"
        }
        db.query("SELECT normalizedSender, pinnedAt FROM thread_pins ORDER BY normalizedSender").use {
            while (it.moveToNext()) out += "p ${it.getString(0)} ${it.getLong(1)}"
        }
        return out
    }

    @Test
    fun `indexed and per-sender scan statements give the same database and result`() {
        val scan = scanDb.openHelper.writableDatabase
        val indexed = indexedDb.openHelper.writableDatabase
        populate(scan)
        populate(indexed)
        assertThat(dump(scan)).isEqualTo(dump(indexed))

        val expected = ThreadRekeyer.rekey(scan, "IR", scanPerSender = true)
        val actual = ThreadRekeyer.rekey(indexed, "IR", scanPerSender = false)

        assertThat(actual).isEqualTo(expected)
        assertThat(actual.rekeyedSenders).isAtLeast(PEOPLE)
        assertThat(actual.mergedThreads).isAtLeast(PEOPLE)
        assertThat(dump(indexed)).isEqualTo(dump(scan))
        // Idempotent.
        assertThat(ThreadRekeyer.rekey(indexed, "IR").mergedThreads).isEqualTo(0)
    }

    private companion object {
        const val PEOPLE = 150
    }
}
