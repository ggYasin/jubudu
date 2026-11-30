package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v30 -> v31: the covering index of the latest-per-thread join is added; rows are untouched. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class InboxCoveringIndexMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `migrate 30 to 31 adds the covering index and keeps the rows`() {
        helper.createDatabase(TEST_DB, 30).apply {
            execSQL(
                "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                    "VALUES (1, 'TESTSENDER', 'TESTSENDER', 'hello', 1000, 'PERSONAL')",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(TEST_DB, 31, true)
        db.query("SELECT COUNT(*) FROM messages").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(1)
        }
        db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'messages'").use {
            val names = buildList { while (it.moveToNext()) add(it.getString(0)) }
            assertThat(names).contains("index_messages_deletedAt_threadId_timestamp_dateSent")
        }
    }

    private companion object {
        const val TEST_DB = "inbox-covering-index-migration-test.db"
    }
}
