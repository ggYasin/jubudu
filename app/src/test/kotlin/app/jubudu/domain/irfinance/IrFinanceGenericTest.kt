package app.jubudu.domain.irfinance

import app.jubudu.domain.irfinance.IrFinanceTestSupport.at
import app.jubudu.domain.irfinance.IrFinanceTestSupport.extractor
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The generic procedure (spec 2.6) on invented messages of banks without a data file. */
class IrFinanceGenericTest {
    private val received = at(1402, 5, 6, 12, 31)

    @Test
    fun `a signed amount with a month-day-time date is a debit with lower confidence`() {
        val body = "بانک ملی\nحساب: 1000000000000\nمبلغ: 1,500,000-\nمانده: 20,000,000\n0105-10:00"
        val r = extractor.extract("Bank Melli", body, at(1402, 1, 5, 10, 2)) as IrFinanceResult.Ledger
        assertThat(r.ruleId).isEqualTo("fin:generic")
        assertThat(r.direction).isEqualTo(IrDirection.DEBIT)
        assertThat(r.amountRial).isEqualTo(1_500_000L)
        assertThat(r.balanceRial).isEqualTo(20_000_000L)
        assertThat(r.account.key).isEqualTo("melli:1000000000000")
        assertThat(r.occurredAt).isEqualTo(at(1402, 1, 5, 10, 0))
        assertThat(r.confidence).isEqualTo(IrConfidence.GENERIC)
    }

    @Test
    fun `the direction comes from the nearest cue before the amount`() {
        val body = "بانک تجارت\nواریز به حساب: 1000000000000\nمبلغ: 2,000,000 ریال\nمانده: 3,000,000 ریال\n1402/05/06 12:30"
        val r = extractor.extract("TejaratBank", body, received) as IrFinanceResult.Ledger
        assertThat(r.direction).isEqualTo(IrDirection.CREDIT)
        assertThat(r.amountRial).isEqualTo(2_000_000L)
        assertThat(r.account.key).isEqualTo("tejarat:1000000000000")
    }

    @Test
    fun `a balance without an amount is a balance update`() {
        val body = "بانک تجارت\nمانده حساب: 4,000,000 ریال\n1402/05/06 12:30"
        val r = extractor.extract("TejaratBank", body, received) as IrFinanceResult.BalanceOnly
        assertThat(r.balanceRial).isEqualTo(4_000_000L)
        assertThat(r.account.key).isEqualTo("tejarat:main")
    }

    @Test
    fun `an unknown direction is filled from the balance change or dropped`() {
        val body = "بانک تجارت\nمبلغ: 500,000 ریال\nمانده: 3,500,000 ریال\nحساب: 1000000000000\n1402/05/06 12:30"
        val filled = extractor.extract("TejaratBank", body, received) { 4_000_000L } as IrFinanceResult.Ledger
        assertThat(filled.direction).isEqualTo(IrDirection.DEBIT)
        val dropped = extractor.extract("TejaratBank", body, received)
        assertThat(dropped).isEqualTo(IrFinanceResult.NotFinance("tejarat", "fin:generic", "direction"))
    }

    @Test
    fun `a guard cue keeps a dynamic password out`() {
        val body = "بانک ملی\nرمز پویا: 123456\nمبلغ: 1,500,000 ریال"
        val r = extractor.extract("Bank Melli", body, received) as IrFinanceResult.NotFinance
        assertThat(r.reason).startsWith("guard:")
    }

    @Test
    fun `Toman advertising is a guard`() {
        val body = "بانک ملی\nمبلغ: 500 هزار تومان جایزه"
        assertThat(extractor.extract("Bank Melli", body, received)).isInstanceOf(IrFinanceResult.NotFinance::class.java)
    }

    @Test
    fun `an overdue balance line is not the balance`() {
        val body = "بانک تجارت\nمانده معوق: 4,000,000 ریال\n1402/05/06 12:30"
        val r = extractor.extract("TejaratBank", body, received)
        assertThat(r).isEqualTo(IrFinanceResult.NotFinance("tejarat", "fin:generic", "no-amount"))
    }

    @Test
    fun `another sender id of a listed bank reaches the generic path as unverified`() {
        val body = "بانک تجارت\nواریز به حساب: 1000000000000\nمبلغ: 2,000,000 ریال\nمانده: 3,000,000 ریال\n1402/05/06 12:30"
        val r = extractor.extract("Tejarat-SMS", body, received) as IrFinanceResult.Ledger
        assertThat(r.unverifiedSender).isTrue()
        assertThat(r.confidence).isEqualTo(IrConfidence.GENERIC)
        assertThat(r.account.key).isEqualTo("tejarat:1000000000000")
        val headerLater = extractor.extract("OtherId", "پیام\n$body", received) as IrFinanceResult.Ledger
        assertThat(headerLater.unverifiedSender).isTrue()
        assertThat(extractor.extract("+989000000001", body, received))
            .isEqualTo(IrFinanceResult.NotFinance(null, null, "sender"))
    }

    @Test
    fun `a bank that prints only the tail of the account keeps one key per printed digits`() {
        val body = "بانک ملی\nمبلغ: 1,500,000-\nمانده: 20,000,000\nحساب: ***12345\n1402/05/06 12:30"
        val r = extractor.extract("Bank Melli", body, received) as IrFinanceResult.Ledger
        assertThat(r.account.key).isEqualTo("melli:12345")
    }

    @Test
    fun `a split message joins two rows of the same sender within 120 seconds`() {
        val first = "بانک تجارت\nواریز به حساب: 1000000000000\nمبلغ: 2,000,000 ریال"
        val second = "\nمانده: 3,000,000 ریال\n1402/05/06 12:30"
        val r = extractor.extractSplit("TejaratBank", first, received, second, received + 30_000) as IrFinanceResult.Ledger
        assertThat(r.amountRial).isEqualTo(2_000_000L)
        assertThat(extractor.extractSplit("TejaratBank", first, received, second, received + 121_000)).isNull()
        assertThat(extractor.extractSplit("TejaratBank", first, received, second.trimStart(), received + 30_000)).isNull()
    }
}
