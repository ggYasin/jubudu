package app.jubudu.data.rules

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.testing.InMemoryPreferencesDataStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The load-time filter of [BundledRuleLoader]. */
@RunWith(RobolectricTestRunner::class)
class BundledRuleFilterTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private val json = Json { ignoreUnknownKeys = true }
    private val dataStore = InMemoryPreferencesDataStore()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() = db.close()

    private fun loader(
        filterVersion: String,
        keep: (RuleDefinition) -> Boolean,
    ) = BundledRuleLoader(context, db.ruleDao(), json, dataStore, keep = keep, filterVersion = filterVersion)

    private fun productionLoader() = loader(BundledRuleScope.VERSION, BundledRuleScope::keeps)

    private fun document(vararg ids: String): String =
        json.encodeToString(
            RuleDocument.serializer(),
            RuleDocument("1.0", ids.map { RuleDefinition(id = it, action = RuleAction(category = "otp")) }),
        )

    private suspend fun storedIds() = db.ruleDao().getAll().map { it.id }

    @Test
    fun `reseed stores only the kept rules and preserves the disabled state`() =
        runBlocking<Unit> {
            val loader = loader("v1") { it.id.startsWith("keep-") }
            loader.ensureLoaded(document("keep-a", "keep-b", "drop-a"))
            assertThat(storedIds()).containsExactly("keep-a", "keep-b")
            db.ruleDao().setEnabled("keep-a", false)

            loader.ensureLoaded(document("keep-a", "keep-b", "keep-c", "drop-a"))

            val rows = db.ruleDao().getAll().associateBy { it.id }
            assertThat(rows.keys).containsExactly("keep-a", "keep-b", "keep-c")
            assertThat(rows.getValue("keep-a").enabled).isFalse()
            assertThat(rows.getValue("keep-b").enabled).isTrue()
        }

    @Test
    fun `a changed filter version reseeds an unchanged asset`() =
        runBlocking<Unit> {
            val text = document("a", "b")
            // A table seeded by a build without a filter.
            BundledRuleLoader(context, db.ruleDao(), json, dataStore).ensureLoaded(text)
            assertThat(storedIds()).containsExactly("a", "b")

            loader("v1") { it.id == "a" }.ensureLoaded(text)
            assertThat(storedIds()).containsExactly("a")

            loader("v2") { it.id == "b" }.ensureLoaded(text)
            assertThat(storedIds()).containsExactly("b")
        }

    @Test
    fun `an unchanged filter version does not reseed`() =
        runBlocking<Unit> {
            val text = document("a")
            loader("v1") { true }.ensureLoaded(text)
            db.ruleDao().setEnabled("a", false)
            val before = db.ruleDao().getAll()

            loader("v1") { true }.ensureLoaded(text)

            assertThat(db.ruleDao().getAll()).isEqualTo(before)
        }

    @Test
    fun `with the production scope the real asset loads only generic rules`() =
        runBlocking<Unit> {
            productionLoader().ensureLoaded()

            val ids = storedIds()
            assertThat(ids).contains("atm-withdrawal-01")
            assertThat(ids.filterNot { it.startsWith("generic-") || it.startsWith("ir-") })
                .containsExactly("atm-withdrawal-01")
        }

    /**
     * This is about bank-specific rules only: the kept generic rules can still
     * match some Indian wording (e.g. "Rs.500 debited from a/c XX1234").
     */
    @Test
    fun `with the production scope a bank-specific rule no longer matches but a generic code rule does`() =
        runBlocking<Unit> {
            val body = "Sent Rs.500.00 From HDFC Bank A/C x1234 To SAMPLE STORE On 02/01/26"
            val unfiltered = BundledRuleLoader(context, db.ruleDao(), json, InMemoryPreferencesDataStore())
            unfiltered.ensureLoaded()
            val allRules = storedRules()
            // Guard against a vacuous test: the unfiltered pack does match it with a bank rule.
            assertThat(matchedRuleId("VM-HDFCBK", body, allRules)).isEqualTo("hdfc-debit-01")

            productionLoader().ensureLoaded()
            val rules = storedRules()

            assertThat(matchedRuleId("VM-HDFCBK", body, rules)).isNull()
            val codeMatch = matchedRuleId("EXAMPLE", "123456 is your OTP. Do not share it with anyone.", rules)
            assertThat(codeMatch).startsWith("generic-otp-")
        }

    private suspend fun storedRules(): List<RuleDefinition> = db.ruleDao().getBySource(RuleSources.BUILTIN).map { it.toDefinition(json)!! }

    private fun matchedRuleId(
        sender: String,
        body: String,
        rules: List<RuleDefinition>,
    ): String? =
        MessageCategorizer(
            ruleEngine = RuleEngine(),
            senderIdLookup = SenderIdLookup { null },
            contactLookup = ContactLookup { false },
        ).categorize(sender = sender, body = body, userRules = emptyList(), builtinRules = rules)
            .matchedRuleId
            // Non-rule stages carry pseudo ids ("@code", "@directory"...); this test is about rules.
            ?.takeUnless { it.startsWith("@") }
}
