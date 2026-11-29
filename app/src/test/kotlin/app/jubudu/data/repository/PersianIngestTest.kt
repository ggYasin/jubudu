package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.RuleEntity
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End to end: a Persian message with a Persian-digit code is stored unchanged, the code is
 * stored as ASCII, the search column and the rule id are recorded. All values are invented.
 */
@RunWith(RobolectricTestRunner::class)
class PersianIngestTest {
    private lateinit var db: JubuduDatabase
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var repository: MessageRepositoryImpl

    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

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
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val ruleJson =
        """{"id":"user:fa-code","name":"fa code","priority":1000,"match":{"body_pattern":"کد ورود: ([0-9]{4,8})"},""" +
            """"action":{"category":"otp","sub_category":"otp","extract":{"otp_code":"${'$'}1"}}}"""

    @Test
    fun `persian digit code is stored as ascii and the body stays as received`() =
        runBlocking<Unit> {
            db.ruleDao().insert(
                RuleEntity(
                    id = "user:fa-code",
                    name = "fa code",
                    priority = 1000,
                    matchJson = """{"body_pattern":"کد ورود: ([0-9]{4,8})"}""",
                    actionJson = """{"category":"otp","sub_category":"otp","extract":{"otp_code":"${'$'}1"}}""",
                    isUserDefined = true,
                    source = "user",
                    createdAt = 1L,
                ),
            )
            val body = "کد ورود: ۴۸۲۹۱۰\n‏این کد را به کسی ندهید"

            val ingest = repository.ingestIncoming("98200035", body, 1_000L)

            val row = db.messageDao().getAll().single()
            assertThat(ingest.entity.category).isEqualTo(Category.OTP)
            assertThat(row.category).isEqualTo(Category.OTP)
            assertThat(row.extractedOtp).isEqualTo("482910")
            assertThat(row.body).isEqualTo(body)
            // Colon became a space, digits ASCII, the direction mark is gone, the newline stays.
            assertThat(row.searchBody).isEqualTo("کد ورود  482910\nاین کد را به کسی ندهید")
            assertThat(row.matchedRuleId).isEqualTo("user:fa-code")
        }

    @Test
    fun `non rule stages record a pseudo rule id and plain ascii bodies have no search body`() =
        runBlocking<Unit> {
            val ingest = repository.ingestIncoming("someone", "hello there", 1_000L)

            assertThat(ingest.entity.matchedRuleId).isEqualTo("@none")
            assertThat(ingest.entity.searchBody).isNull()
        }

    @Test
    fun `iran number forms land in one thread`() =
        runBlocking<Unit> {
            SenderNormalizer.defaultRegion = "IR"
            try {
                val a = repository.ingestIncoming("+989000000001", "salam", 1_000L)
                val b = repository.ingestIncoming("09000000001", "salam again", 2_000L)
                assertThat(b.entity.threadId).isEqualTo(a.entity.threadId)
                assertThat(b.entity.normalizedSender).isEqualTo("9000000001")
            } finally {
                SenderNormalizer.defaultRegion = null
            }
        }
}
