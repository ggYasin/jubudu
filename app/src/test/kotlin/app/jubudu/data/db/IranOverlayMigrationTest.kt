package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v25 -> v26: the rule_overlay and family_switch tables are added; existing data is untouched. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class IranOverlayMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `migrate 25 to 26 adds the overlay tables and keeps messages`() {
        helper.createDatabase(TEST_DB, 25).apply {
            execSQL(
                "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) VALUES (1, 'TESTSENDER', 'TESTSENDER', 'hello', 1000, 'PERSONAL')",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(TEST_DB, 26, true)
        db.query("SELECT COUNT(*) FROM messages").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(1)
        }
        for (table in listOf("rule_overlay", "family_switch")) {
            db.query("SELECT COUNT(*) FROM $table").use {
                it.moveToFirst()
                assertThat(it.getInt(0)).isEqualTo(0)
            }
        }
        db.execSQL(
            "INSERT INTO rule_overlay (family, phraseId, text, action, createdAt, outcome) VALUES ('marketing', 'marketing:00000000', 'x', 'DISABLE', 1, NULL)",
        )
        db.execSQL("INSERT INTO family_switch (family, enabled, outcomeOverride) VALUES ('political', 0, 'PROMO')")
        db.query("SELECT enabled, outcomeOverride FROM family_switch WHERE family = 'political'").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(0)
            assertThat(it.getString(1)).isEqualTo("PROMO")
        }
    }

    private companion object {
        const val TEST_DB = "iran-overlay-migration-test.db"
    }
}
