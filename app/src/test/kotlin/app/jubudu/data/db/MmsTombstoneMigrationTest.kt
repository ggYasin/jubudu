package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v26 -> v27: the provider_mms_tombstones table is added; existing data and SMS tombstones are untouched. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class MmsTombstoneMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `migrate 26 to 27 adds the mms tombstone table and keeps existing rows`() {
        helper.createDatabase(TEST_DB, 26).apply {
            execSQL(
                "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) VALUES (1, 'TESTSENDER', 'TESTSENDER', 'hello', 1000, 'PERSONAL')",
            )
            execSQL("INSERT INTO provider_tombstones (systemSmsId, bodyHash, timestamp, deletedAt) VALUES (7, 11, 1000, 2000)")
            close()
        }
        val db = helper.runMigrationsAndValidate(TEST_DB, 27, true)
        for (table in listOf("messages", "provider_tombstones")) {
            db.query("SELECT COUNT(*) FROM $table").use {
                it.moveToFirst()
                assertThat(it.getInt(0)).isEqualTo(1)
            }
        }
        db.query("SELECT COUNT(*) FROM provider_mms_tombstones").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(0)
        }
        db.execSQL("INSERT INTO provider_mms_tombstones (systemMmsId, bodyHash, timestamp, deletedAt) VALUES (9, 5, 3000, 4000)")
        db.query("SELECT bodyHash, timestamp FROM provider_mms_tombstones WHERE systemMmsId = 9").use {
            it.moveToFirst()
            assertThat(it.getLong(0)).isEqualTo(5L)
            assertThat(it.getLong(1)).isEqualTo(3000L)
        }
    }

    private companion object {
        const val TEST_DB = "mms-tombstone-migration-test.db"
    }
}
