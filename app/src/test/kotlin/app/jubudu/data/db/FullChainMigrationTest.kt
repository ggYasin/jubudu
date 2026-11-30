package app.jubudu.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A4: a v24 database is migrated to the current version by the REAL Room builder (the one the app uses), which validates the
 * result against the ENTITY classes - not against the committed schema JSONs, which the helper tests trust.
 */
@RunWith(RobolectricTestRunner::class)
class FullChainMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `a v24 database opens at the current version with the real builder`() =
        runBlocking {
            helper.createDatabase(TEST_DB, 24).apply {
                execSQL(
                    "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                        "VALUES (1, 'TESTSENDER', 'TESTSENDER', 'hello', 1000, 'PERSONAL')",
                )
                close()
            }
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.databaseBuilder(context, JubuduDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
            try {
                assertThat(db.messageDao().getAll()).hasSize(1)
                assertThat(db.accountDao().getAll()).isEmpty()
                assertThat(db.transactionDao().getAll()).isEmpty()
                for (table in listOf("call_records", "conversation_settings", "finance_overrides")) {
                    val cursor = db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM $table")
                    cursor.use { assertThat(it.moveToFirst()).isTrue() }
                }
            } finally {
                db.close()
            }
        }

    private companion object {
        const val TEST_DB = "full-chain-migration-test.db"
    }
}
