package app.jubudu.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.db.FinanceOverrideEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.TransactionFlags
import app.jubudu.data.iranrules.IranPackProvider
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.ContactLookup
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.iranrules.IranOverlay
import app.jubudu.domain.iranrules.IranPack
import app.jubudu.domain.iranrules.IranPackAsset
import app.jubudu.domain.iranrules.IranPackMerge
import app.jubudu.domain.iranrules.IranPackTestSupport
import app.jubudu.domain.irfinance.IrFinanceTestSupport
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.MerchantCategory
import app.jubudu.domain.model.SubCategory
import app.jubudu.domain.model.TransactionType
import app.jubudu.ui.finance.MonthSummary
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
 * The Iranian finance path through the real ingestion and re-sort (finance-port-spec 4.3, 3.2, 4.5, 4.4): persistence,
 * the merchant join in both arrival orders, own-transfer pairing and user overrides. Invented messages only.
 */
@RunWith(RobolectricTestRunner::class)
class IranFinanceIngestionTest {
    private lateinit var db: JubuduDatabase
    private lateinit var repository: MessageRepositoryImpl

    private suspend fun txs() = db.transactionDao().getAll()

    private fun body(id: String): String {
        val fixture = IrFinanceTestSupport.fixtures("shahr").first { it.id == id }
        return fixture.body
    }

    private val t0 = IrFinanceTestSupport.at(1400, 10, 1, 10, 10, 0)
    private val t30 = IrFinanceTestSupport.at(1400, 10, 1, 10, 10, 30)
    private val t90 = IrFinanceTestSupport.at(1400, 10, 1, 10, 11, 30)

    /** Fixture debit (account 1000..) moved to the test amount and time. */
    private val debit =
        body("bank-shahr-debit-01")
            .replace("1,234,567", "1,234,000")
            .replace("1400/01/2 03:04:05", "1400/10/1 10:10:30")
    private val otp = body("bank-shahr-otp-01")
    private val credit =
        body("bank-shahr-credit-01")
            .replace("1000000000000", "2000000000000")
            .replace("7,654,321", "1,234,000")
            .replace("1400/06/16 16:16:16", "1400/10/1 10:11:30")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val json = Json { ignoreUnknownKeys = true }
        val packFile = IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json")
        val asset = IranPackAsset.parse(packFile.readText())
        val base = IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }
        val pack: IranPack = IranPackMerge.merge(base, IranOverlay.EMPTY)
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopDataStore),
                json = json,
                iranPack =
                    object : IranPackProvider {
                        override suspend fun getOrNull(): IranPack = pack
                    },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a ledger message is persisted with bank time and lifted to important transaction`() =
        runBlocking {
            val m = repository.insertIncoming("Bank Shahr", debit, t30 + 5_000)
            val tx = txs().single()
            assertThat(tx.currency).isEqualTo("IRR")
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(1_234_000.0)
            assertThat(tx.balance).isEqualTo(9_876_543.0)
            assertThat(tx.timestamp).isEqualTo(t30)
            assertThat(tx.ruleId).isEqualTo("fin:shahr:txn")
            assertThat(tx.kind).isNotNull()
            assertThat(tx.rawSmsId).isEqualTo(m.id)
            assertThat(tx.accountNumber).isEqualTo("1000000000000")
            val account = db.accountDao().getAll().single()
            assertThat(account.currency).isEqualTo("IRR")
            assertThat(account.lastKnownBalance).isEqualTo(9_876_543.0)
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            assertThat(m.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(m.extractedDataJson).contains("\"currency\":\"IRR\"")
            assertThat(m.extractedDataJson).contains("\"amount\":\"1234000\"")
        }

    @Test
    fun `the dynamic password gives the merchant and never a row`() =
        runBlocking {
            val code = repository.insertIncoming("98200035", otp, t0)
            repository.insertIncoming("Bank Shahr", debit, t30)
            val tx = txs().single()
            assertThat(tx.merchantName).isNotNull()
            assertThat(tx.merchantSourceSmsId).isEqualTo(code.id)
        }

    @Test
    fun `a debit that arrives before its dynamic password is fixed up late`() =
        runBlocking {
            repository.insertIncoming("Bank Shahr", debit, t30)
            assertThat(txs().single().merchantName).isNull()
            val code = repository.insertIncoming("98200035", otp, t0 + 60_000)
            val tx = txs().single()
            assertThat(tx.merchantSourceSmsId).isEqualTo(code.id)
            assertThat(tx.merchantName).isNotNull()
        }

    @Test
    fun `a debit and a credit of the same amount between two own accounts are paired and leave the totals`() =
        runBlocking {
            repository.insertIncoming("Bank Shahr", debit, t30)
            repository.insertIncoming("Bank Shahr", credit, t90)
            val rows = txs()
            assertThat(rows).hasSize(2)
            assertThat(rows.all { it.flags and TransactionFlags.OWN_TRANSFER != 0 }).isTrue()
            assertThat(rows.all { it.kind == "own-transfer" }).isTrue()
            val cards = MonthSummary.CardIdentity(emptySet(), emptySet())
            assertThat(rows.all { MonthSummary.isExcluded(it, cards) }).isTrue()
        }

    @Test
    fun `user overrides survive a re-sort and not-a-transaction removes the row`() =
        runBlocking {
            val m = repository.insertIncoming("Bank Shahr", debit, t30)
            db.financeOverrideDao().upsert(FinanceOverrideEntity(m.id, title = "Rent", excluded = true, updatedAt = 1L))
            repository.recategorizeAll()
            val tx = txs().single()
            assertThat(tx.merchantName).isEqualTo("Rent")
            assertThat(tx.flags and TransactionFlags.USER_EXCLUDED).isNotEqualTo(0)
            db.financeOverrideDao().upsert(FinanceOverrideEntity(m.id, notFinance = true, updatedAt = 2L))
            repository.recategorizeAll()
            assertThat(txs()).isEmpty()
        }

    @Test
    fun `live corrections apply at once and the not-a-transaction action removes the row`() =
        runBlocking {
            repository.insertIncoming("Bank Shahr", debit, t30)
            val corrections = FinanceCorrections(db, Json { ignoreUnknownKeys = true })
            val id = txs().single().id
            corrections.apply(id, FinanceCorrection.Title("Rent"))
            corrections.apply(id, FinanceCorrection.Category(MerchantCategory.UTILITY_BILL))
            corrections.apply(id, FinanceCorrection.Excluded(true))
            val tx = db.transactionDao().findById(id)!!
            assertThat(tx.merchantName).isEqualTo("Rent")
            assertThat(tx.category).isEqualTo(MerchantCategory.UTILITY_BILL)
            assertThat(tx.flags and TransactionFlags.USER_EXCLUDED).isNotEqualTo(0)
            corrections.apply(id, FinanceCorrection.NotTransaction)
            assertThat(txs()).isEmpty()
            val saved = db.financeOverrideDao().getAll()
            assertThat(saved.first().notFinance).isTrue()
            val account = db.accountDao().getAll().single()
            corrections.setNickname(account.id, " Salary ")
            assertThat(db.accountDao().findById(account.id)!!.nickname).isEqualTo("Salary")
        }

    @Test
    fun `reset actions drop the title and the category correction`() =
        runBlocking {
            repository.insertIncoming("Bank Shahr", debit, t30)
            val corrections = FinanceCorrections(db, Json { ignoreUnknownKeys = true }) { "FOOD" }
            val id = txs().single().id
            val derived = db.transactionDao().findById(id)!!
            corrections.apply(id, FinanceCorrection.Title("Rent"))
            corrections.apply(id, FinanceCorrection.Category(MerchantCategory.UTILITY_BILL))
            corrections.apply(id, FinanceCorrection.ResetTitle)
            corrections.apply(id, FinanceCorrection.ResetCategory)
            val tx = db.transactionDao().findById(id)!!
            assertThat(tx.merchantName).isEqualTo(derived.merchantName)
            assertThat(tx.category).isNotEqualTo(MerchantCategory.UTILITY_BILL)
            val saved = db.financeOverrideDao().getAll().single()
            assertThat(saved.title).isNull()
            assertThat(saved.category).isNull()
        }

    @Test
    fun `a split message is recovered from the second row and a missing direction from the last balance`() =
        runBlocking {
            val lines = debit.split("\n")
            repository.insertIncoming("Bank Shahr", lines.dropLast(2).joinToString("\n"), t30)
            repository.insertIncoming("Bank Shahr", "\n" + lines.takeLast(2).joinToString("\n"), t30 + 20_000)
            assertThat(txs().single().amount).isEqualTo(1_234_000.0)
            val first = "بانک تجارت\nواریز به حساب: 1000000000000\nمبلغ: 1,000,000 ریال\nمانده: 4,000,000 ریال\n1402/05/06 12:30"
            val second = "بانک تجارت\nمبلغ: 500,000 ریال\nمانده: 3,500,000 ریال\nحساب: 1000000000000\n1402/05/06 12:40"
            repository.insertIncoming("TejaratBank", first, t90)
            repository.insertIncoming("TejaratBank", second, t90 + 60_000)
            val tejarat = txs().filter { it.ruleId == "fin:generic" }
            assertThat(tejarat.map { it.type }).containsExactly(TransactionType.CREDIT, TransactionType.DEBIT).inOrder()
            Unit
        }

    private object NoopDataStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }
}
