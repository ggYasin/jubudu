package app.jubudu.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** v28 -> v29: the Iranian finance columns and the finance_overrides table; existing rows keep their data. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
class FinanceIranMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JubuduDatabase::class.java)

    @Test
    fun `migrate 28 to 29 adds finance columns and overrides table`() {
        helper.createDatabase(TEST_DB, 28).apply {
            execSQL(
                "INSERT INTO transactions (amount, currency, type, accountNumber, bankName, timestamp, category, rawSmsId) " +
                    "VALUES (100.0, 'INR', 'DEBIT', '1234', 'TESTBANK', 1000, 'OTHER', 1)",
            )
            execSQL(
                "INSERT INTO accounts (accountNumber, bankName, type, currency, lastUpdated) " +
                    "VALUES ('1234', 'TESTBANK', 'SAVINGS', 'INR', 1000)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(TEST_DB, 29, true)
        db.query("SELECT amount, kind, ruleId, merchantSourceSmsId, flags FROM transactions").use {
            it.moveToFirst()
            assertThat(it.getDouble(0)).isEqualTo(100.0)
            assertThat(it.isNull(1)).isTrue()
            assertThat(it.isNull(2)).isTrue()
            assertThat(it.isNull(3)).isTrue()
            assertThat(it.getInt(4)).isEqualTo(0)
        }
        db.query("SELECT nickname FROM accounts").use {
            it.moveToFirst()
            assertThat(it.isNull(0)).isTrue()
        }
        db.execSQL("INSERT INTO finance_overrides (rawSmsId, title, excluded, updatedAt) VALUES (1, 'Rent', 1, 5)")
        db.query("SELECT title, excluded, notFinance, ownTransfer FROM finance_overrides").use {
            it.moveToFirst()
            assertThat(it.getString(0)).isEqualTo("Rent")
            assertThat(it.getInt(1)).isEqualTo(1)
            assertThat(it.getInt(2)).isEqualTo(0)
            assertThat(it.isNull(3)).isTrue()
        }
    }

    private companion object {
        const val TEST_DB = "finance-iran-migration-test.db"
    }
}
