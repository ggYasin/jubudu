package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v27 -> v28: the conversation_settings table is added; existing messages are untouched. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class ConversationSettingsMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `migrate 27 to 28 adds the conversation settings table`() {
        helper.createDatabase(TEST_DB, 27).apply {
            execSQL(
                "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) VALUES (1, 'TESTSENDER', 'TESTSENDER', 'hello', 1000, 'PERSONAL')",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(TEST_DB, 28, true)
        db.query("SELECT COUNT(*) FROM messages").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(1)
        }
        db.execSQL("INSERT INTO conversation_settings (senderKey, neverCode, updatedAt) VALUES ('TESTSENDER', 1, 5)")
        db.query("SELECT neverSpam, alwaysSpam, neverCode, usesCompany, strictness FROM conversation_settings").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(0)
            assertThat(it.getInt(1)).isEqualTo(0)
            assertThat(it.getInt(2)).isEqualTo(1)
            assertThat(it.getInt(3)).isEqualTo(0)
            assertThat(it.isNull(4)).isTrue()
        }
    }

    private companion object {
        const val TEST_DB = "conversation-settings-migration-test.db"
    }
}
