package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v29 -> v30: the call_records table is added; existing messages are untouched. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class CallRecordsMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `migrate 29 to 30 adds the call records table`() {
        helper.createDatabase(TEST_DB, 29).apply {
            execSQL(
                "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                    "VALUES (1, 'TESTSENDER', 'TESTSENDER', 'hello', 1000, 'PERSONAL')",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(TEST_DB, 30, true)
        db.query("SELECT COUNT(*) FROM messages").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(1)
        }
        db.execSQL("INSERT INTO call_records (callerKey, callTime, count, sourceMessageId) VALUES ('9000000001', 5, 2, 1)")
        db.query("SELECT callerKey, count FROM call_records").use {
            it.moveToFirst()
            assertThat(it.getString(0)).isEqualTo("9000000001")
            assertThat(it.getInt(1)).isEqualTo(2)
        }
    }

    private companion object {
        const val TEST_DB = "call-records-migration-test.db"
    }
}
