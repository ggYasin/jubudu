package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.VerdictRecord
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.data.rules.RuleExporter
import app.jubudu.data.rules.RuleImporter
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.domain.rules.SenderRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Manual "Spam" / "Not spam" choices (F11, F23) against a real in-memory database. This is a
 * Robolectric class, so it carries no JUnit timeout rule; every body is bounded by [guarded].
 * Fixtures are synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class ManualVerdictTest {
    private lateinit var db: JubuduDatabase
    private lateinit var repository: MessageRepositoryImpl
    private lateinit var rules: RuleRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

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
        val loader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore)
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = loader,
                json = json,
            )
        rules = RuleRepositoryImpl(db.ruleDao(), loader, RuleImporter(json), RuleExporter(json), json)
    }

    @After
    fun tearDown() = db.close()

    private fun guarded(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private val promo = "Mega sale this weekend! Flat 70% off on everything at JUNKCO. Visit our store now."
    private val otpBody = "482913 is your OTP for login. Valid for 10 minutes."
    private val debitBody = "Rs.2,500.00 debited from A/c XX1234 on 12-07-26 to VPA shop@upi. Avl Bal Rs.10,000.00"
    private val sender = "VM-JUNKCO-S"

    private suspend fun row(id: Long) = db.messageDao().getById(id)!!

    private suspend fun inventory() = repository.observeVerdictInventory().first()

    private suspend fun spamNoRuleIds() = inventory().markedSpamNoRule.map { it.message.id }

    @Test
    fun `a spam choice survives Sort messages again and a sender re-sort`() =
        guarded {
            val m = repository.insertIncoming(sender, promo, 1_000L)
            val classified = m.category
            assertThat(classified).isNotEqualTo(Category.SPAM)
            repository.setVerdict(listOf(m.id), Category.SPAM)
            assertThat(row(m.id).category).isEqualTo(Category.SPAM)
            assertThat(row(m.id).userCategory).isEqualTo(Category.SPAM)
            assertThat(row(m.id).userCategoryAt).isNotNull()

            repository.recategorizeAll(null) { _, _ -> }
            assertThat(row(m.id).category).isEqualTo(Category.SPAM)
            repository.recategorizeSenderCore(SenderRule.senderCore(sender))
            assertThat(row(m.id).category).isEqualTo(Category.SPAM)
        }

    @Test
    fun `a spam choice on a code and on a bank transaction stays spam and derives no finance rows`() =
        guarded {
            val otp = repository.insertIncoming(sender, otpBody, 1_000L)
            val debit = repository.insertIncoming(sender, debitBody, 2_000L)
            assertThat(otp.category).isEqualTo(Category.OTP)
            assertThat(db.transactionDao().getAll().map { it.rawSmsId }).contains(debit.id)

            repository.setVerdict(listOf(otp.id, debit.id), Category.SPAM)
            repository.recategorizeAll(null) { _, _ -> }

            for (id in listOf(otp.id, debit.id)) {
                val r = row(id)
                assertThat(r.category).isEqualTo(Category.SPAM)
                assertThat(r.subCategory).isNull()
                assertThat(r.extractedOtp).isNull()
                assertThat(r.extractedDataJson).isNull()
            }
            assertThat(db.transactionDao().getAll().map { it.rawSmsId }).doesNotContain(debit.id)
        }

    @Test
    fun `clearing the choice restores the classified category, code and finance rows`() =
        guarded {
            val otp = repository.insertIncoming(sender, otpBody, 1_000L)
            val debit = repository.insertIncoming(sender, debitBody, 2_000L)
            repository.setVerdict(listOf(otp.id, debit.id), Category.SPAM)
            repository.setVerdict(listOf(otp.id, debit.id), null)

            assertThat(row(otp.id).category).isEqualTo(Category.OTP)
            assertThat(row(otp.id).extractedOtp).isEqualTo("482913")
            assertThat(row(otp.id).userCategory).isNull()
            assertThat(row(otp.id).userCategoryAt).isNull()
            assertThat(row(debit.id).category).isEqualTo(Category.IMPORTANT)
            assertThat(db.transactionDao().getAll().map { it.rawSmsId }).contains(debit.id)
        }

    @Test
    fun `Not spam stores the category the message gets when spam rules are ignored`() =
        guarded {
            val m = repository.insertIncoming(sender, promo, 1_000L)
            val withoutRule = m.category
            rules.addUserRule(SenderRule.definition(sender, "spam", id = "user_spam"))
            repository.recategorizeAll(null) { _, _ -> }
            assertThat(row(m.id).category).isEqualTo(Category.SPAM)

            repository.markNotSpam(listOf(m.id))
            assertThat(row(m.id).category).isEqualTo(withoutRule)
            assertThat(row(m.id).userCategory).isEqualTo(withoutRule)
            // The classifier still ran: what the rules would do is recorded.
            assertThat(row(m.id).matchedRuleId).isEqualTo("user_spam")

            repository.recategorizeAll(null) { _, _ -> }
            assertThat(row(m.id).category).isEqualTo(withoutRule)
            assertThat(row(m.id).matchedRuleId).isEqualTo("user_spam")
        }

    @Test
    fun `Not spam is never spam, not frozen - later rules still move the message between the other categories`() =
        guarded {
            rules.addUserRule(SenderRule.definition(sender, "spam", id = "user_spam"))
            val m = repository.insertIncoming(sender, promo, 1_000L)
            repository.markNotSpam(listOf(m.id))
            val marker = row(m.id).userCategory
            assertThat(marker).isNotEqualTo(Category.SPAM)

            // "Always sort as Important" for the sender: the message follows it on the next sort.
            rules.addUserRule(SenderRule.definition(sender, "important", id = "user_imp"))
            repository.recategorizeSenderCore(SenderRule.senderCore(sender))
            val after = row(m.id)
            assertThat(after.category).isEqualTo(Category.IMPORTANT)
            assertThat(after.userCategory).isNotNull() // still marked
            repository.recategorizeAll(null) { _, _ -> }
            assertThat(row(m.id).category).isEqualTo(Category.IMPORTANT)
            assertThat(row(m.id).userCategory).isNotNull()
        }

    @Test
    fun `F11 inventory follows the current rules`() =
        guarded {
            val m = repository.insertIncoming(sender, promo, 1_000L)
            repository.setVerdict(listOf(m.id), Category.SPAM)
            assertThat(spamNoRuleIds()).containsExactly(m.id)

            // A spam rule is added: the rule now covers the message, with no re-sort (S2).
            rules.addUserRule(SenderRule.definition(sender, "spam", id = "user_spam"))
            assertThat(inventory().markedSpamNoRule).isEmpty()

            // Disabled: the matched rule is no longer in the current rule set, so it is a member again.
            rules.setRuleEnabled("user_spam", false)
            assertThat(spamNoRuleIds()).containsExactly(m.id)
            rules.setRuleEnabled("user_spam", true)
            assertThat(inventory().markedSpamNoRule).isEmpty()
            rules.deleteRule("user_spam")
            assertThat(spamNoRuleIds()).containsExactly(m.id)
        }

    @Test
    fun `F23 inventory lists the matching rule and follows the current rules`() =
        guarded {
            rules.addUserRule(SenderRule.definition(sender, "spam", id = "user_spam"))
            val m = repository.insertIncoming(sender, promo, 1_000L)
            assertThat(m.category).isEqualTo(Category.SPAM)
            repository.markNotSpam(listOf(m.id))

            val entries = repository.observeVerdictInventory().first().markedNotSpamRuleMatched
            assertThat(entries.map { it.message.id }).containsExactly(m.id)
            assertThat(entries.single().rule!!.id).isEqualTo("user_spam")
            assertThat(entries.single().rule!!.name).isNotNull()

            rules.setRuleEnabled("user_spam", false)
            assertThat(inventory().markedNotSpamRuleMatched).isEmpty()
            rules.setRuleEnabled("user_spam", true)
            rules.deleteRule("user_spam")
            assertThat(inventory().markedNotSpamRuleMatched).isEmpty()
        }

    @Test
    fun `verdicts re-attach by sender key, timestamp and body hash`() =
        guarded {
            val m = repository.insertIncoming(sender, promo, 1_000L)
            repository.setVerdict(listOf(m.id), Category.SPAM)
            val records = repository.verdictRecords()
            assertThat(records).hasSize(1)

            repository.setVerdict(listOf(m.id), null)
            assertThat(row(m.id).userCategory).isNull()
            val wrong = records.single().copy(bodyHash = records.single().bodyHash + 1)
            assertThat(repository.attachVerdicts(listOf<VerdictRecord>(wrong))).isEqualTo(0)
            assertThat(repository.attachVerdicts(records)).isEqualTo(1)
            assertThat(row(m.id).category).isEqualTo(Category.SPAM)
            assertThat(row(m.id).userCategory).isEqualTo(Category.SPAM)
        }
}
