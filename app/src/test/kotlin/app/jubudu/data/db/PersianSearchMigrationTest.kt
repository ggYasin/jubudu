package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v24 -> v25: new columns, thread re-keying under the Iran key, searchBody backfill, search FTS rebuild. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class PersianSearchMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Before
    fun setUp() {
        SenderNormalizer.defaultRegion = "IR"
    }

    @After
    fun tearDown() {
        SenderNormalizer.defaultRegion = null
    }

    private fun SupportSQLiteDatabase.insertV24(
        threadId: Long,
        sender: String,
        normalizedSender: String,
        body: String,
        timestamp: Long,
    ) {
        execSQL(
            "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) VALUES (?, ?, ?, ?, ?, 'PERSONAL')",
            arrayOf<Any?>(threadId, sender, normalizedSender, body, timestamp),
        )
    }

    private fun SupportSQLiteDatabase.scalarLong(sql: String): Long =
        query(sql).use {
            it.moveToFirst()
            it.getLong(0)
        }

    @Test
    fun `migration re-keys iran numbers, fills searchBody and rebuilds the search index`() {
        helper.createDatabase(TEST_DB, 24).apply {
            // Under the v24 key the two spellings of one number differ.
            insertV24(1, "+989000000001", "9000000001", "plain text", 1_000)
            insertV24(2, "09000000001", "09000000001", "كتاب ۱۲۳۴۵، سلام", 2_000)
            insertV24(3, "98200035", "98200035", "می‌خواهم Code", 3_000)
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 25, true)

        val sql =
            "SELECT threadId, normalizedSender, searchBody, matchedRuleId, userCategory, userCategoryAt " +
                "FROM messages ORDER BY id"
        db.query(sql).use { c ->
            assertThat(c.count).isEqualTo(3)
            c.moveToNext()
            assertThat(c.getLong(0)).isEqualTo(1L)
            assertThat(c.getString(1)).isEqualTo("9000000001")
            assertThat(c.isNull(2)).isTrue() // "plain text" equals its search form
            assertThat(c.isNull(3)).isTrue()
            assertThat(c.isNull(4)).isTrue()
            assertThat(c.isNull(5)).isTrue()
            c.moveToNext()
            assertThat(c.getLong(0)).isEqualTo(1L) // merged into the smaller thread id
            assertThat(c.getString(1)).isEqualTo("9000000001")
            assertThat(c.getString(2)).isEqualTo("کتاب 12345  سلام")
            c.moveToNext()
            assertThat(c.getLong(0)).isEqualTo(3L)
            assertThat(c.getString(2)).isEqualTo("می خواهم code")
        }
        // The bodies themselves are untouched.
        db.query("SELECT body FROM messages WHERE id = 2").use { c ->
            c.moveToFirst()
            assertThat(c.getString(0)).isEqualTo("كتاب ۱۲۳۴۵، سلام")
        }
        assertThat(db.scalarLong("SELECT COUNT(*) FROM messages_search_fts WHERE messages_search_fts MATCH '12345*'")).isEqualTo(1L)
        assertThat(db.scalarLong("SELECT COUNT(*) FROM messages_search_fts WHERE messages_search_fts MATCH 'code*'")).isEqualTo(1L)
        assertThat(db.scalarLong("SELECT COUNT(*) FROM messages_fts WHERE messages_fts MATCH 'plain*'")).isEqualTo(1L)
        // The sync triggers are back: a later insert is indexed.
        db.execSQL(
            "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category, searchBody) " +
                "VALUES (9, 'x', 'X', 'b', 9, 'PERSONAL', 'zebra')",
        )
        assertThat(db.scalarLong("SELECT COUNT(*) FROM messages_search_fts WHERE messages_search_fts MATCH 'zebra*'")).isEqualTo(1L)
        // The delete-guard table exists and is empty.
        assertThat(db.scalarLong("SELECT COUNT(*) FROM provider_tombstones")).isEqualTo(0L)
    }

    @Test
    fun `migration of fifty thousand rows stays within a generous bound`() {
        helper.createDatabase(TEST_DB, 24).apply {
            beginTransaction()
            try {
                val stmt =
                    compileStatement(
                        "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                            "VALUES (?, ?, ?, ?, ?, 'PERSONAL')",
                    )
                for (i in 1..ROWS) {
                    val persian = i % 2 == 0
                    stmt.clearBindings()
                    stmt.bindLong(1, (i % 500).toLong() + 1)
                    stmt.bindString(2, if (i % 3 == 0) "0900000${"%04d".format(i % 1000)}" else "+98900000${"%04d".format(i % 1000)}")
                    stmt.bindString(3, "k$i")
                    stmt.bindString(4, if (persian) "كد ورود ۱۲۳۴۵ شما، سلام $i" else "Hello world $i")
                    stmt.bindLong(5, i.toLong())
                    stmt.executeInsert()
                }
                stmt.close()
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
            close()
        }

        val started = System.nanoTime()
        val db = helper.runMigrationsAndValidate(TEST_DB, 25, true)
        val ms = (System.nanoTime() - started) / 1_000_000
        println("PersianSearchMigration 24->25 of $ROWS rows took $ms ms")

        assertThat(db.scalarLong("SELECT COUNT(*) FROM messages")).isEqualTo(ROWS.toLong())
        // Only the Persian half needs a copy; "Hello world N" tokenises the same without one.
        assertThat(db.scalarLong("SELECT COUNT(*) FROM messages WHERE searchBody IS NOT NULL")).isEqualTo((ROWS / 2).toLong())
        assertThat(ms).isLessThan(BOUND_MS)
    }

    private companion object {
        const val TEST_DB = "persian-search-migration.db"
        const val ROWS = 50_000
        const val BOUND_MS = 45_000L
    }
}
