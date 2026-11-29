package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The remembered key region: re-key once when a region becomes known or changes, never otherwise. */
@RunWith(RobolectricTestRunner::class)
class SenderKeyRegionGuardTest {
    private lateinit var db: JubuduDatabase
    private lateinit var store: DataStore<Preferences>
    private lateinit var guard: SenderKeyRegionGuard

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JubuduDatabase::class.java).allowMainThreadQueries().build()
        store = PreferenceDataStoreFactory.create { File.createTempFile("region_guard", ".preferences_pb") }
        guard = SenderKeyRegionGuard(db, store, CoroutineScope(Dispatchers.Unconfined))
        // Rows keyed with no region known: the two spellings sit in two threads.
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                "VALUES (1, '+989000000001', '989000000001', 'a', 1, 'PERSONAL')",
        )
        sql.execSQL(
            "INSERT INTO messages (threadId, sender, normalizedSender, body, timestamp, category) " +
                "VALUES (2, '09000000001', '09000000001', 'b', 2, 'PERSONAL')",
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun threadCount(): Int =
        db.openHelper.writableDatabase.query("SELECT COUNT(DISTINCT threadId) FROM messages").use {
            it.moveToFirst()
            it.getInt(0)
        }

    @Test
    fun `an unknown region does nothing`() =
        runBlocking {
            assertThat(guard.reconcile(null)).isFalse()
            assertThat(threadCount()).isEqualTo(2)
            assertThat(store.data.first()[SenderKeyRegionGuard.KEY_REGION]).isNull()
        }

    @Test
    fun `a newly known region re-keys once and remembers it`() =
        runBlocking {
            assertThat(guard.reconcile("IR")).isTrue()
            assertThat(threadCount()).isEqualTo(1)
            assertThat(store.data.first()[SenderKeyRegionGuard.KEY_REGION]).isEqualTo("IR")

            assertThat(guard.reconcile("IR")).isFalse()
        }

    @Test
    fun `a different region re-runs the re-key`() =
        runBlocking {
            guard.reconcile("IR")
            assertThat(guard.reconcile("PL")).isTrue()
            assertThat(store.data.first()[SenderKeyRegionGuard.KEY_REGION]).isEqualTo("PL")
        }
}
