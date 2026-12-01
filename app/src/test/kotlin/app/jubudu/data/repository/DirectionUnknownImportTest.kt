package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Restored rows of unknown direction are stored as received/UNKNOWN and never classified or derived from. */
@RunWith(RobolectricTestRunner::class)
class DirectionUnknownImportTest {
    private lateinit var db: JubuduDatabase
    private val json = Json { ignoreUnknownKeys = true }
    private val deletedSystemIds = mutableListOf<Long>()
    private var keywords = emptySet<String>()
    private var binEnabled = true

    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore),
                json = json,
                systemSmsDeleter = { ids ->
                    deletedSystemIds += ids
                    ids.size
                },
                blockedKeywords = { keywords },
                recycleBinEnabled = { binEnabled },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** A transaction-bearing promo shape: without blocking it would derive finance rows. */
    @Test
    fun `a direction-unknown row is UNKNOWN, incoming and derives nothing`() =
        runBlocking {
            val body = "Your account 1234 was debited Rs. 500000 balance Rs. 100. Reply YES"
            val row =
                ImportedSmsRow(
                    systemSmsId = -5L,
                    sender = "BX-BANKCO",
                    body = body,
                    timestampMs = 1_000L,
                    isRead = false,
                    enriched = null,
                    directionUnknown = true,
                )
            val inserted = repository.persistImportedPage(listOf(row))

            assertThat(inserted).hasSize(1)
            assertThat(inserted[0].isOutgoing).isFalse()
            assertThat(inserted[0].category).isEqualTo(app.jubudu.domain.model.Category.UNKNOWN)
            assertThat(db.transactionDao().getAll()).isEmpty()
            assertThat(db.accountDao().getAll()).isEmpty()
        }
}
