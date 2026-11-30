package app.jubudu.domain.irfinance

import app.jubudu.domain.irfinance.IrFinanceTestSupport.at
import app.jubudu.domain.irfinance.IrFinanceTestSupport.extractor
import app.jubudu.domain.irfinance.IrFinanceTestSupport.pack
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.random.Random

class IrFinanceExtractorTest {
    private val all = IrFinanceTestSupport.fixtures()

    private fun run(f: IrFinanceFixture) = extractor.extract(f.sender, f.body, f.receivedAt)

    private fun templateOf(ruleId: String): IrCompiledTemplate? {
        val parts = ruleId.split(':')
        if (parts.size != 3) return null
        return pack.bankByKey(parts[1])?.templates?.firstOrNull { it.data.id == parts[2] }
    }

    @Test
    fun `every fixture with a rule id is decided by that template and has the result type of its class`() {
        for (f in all) {
            val expected = f.expectRuleId ?: continue
            val r = run(f)
            val cls = templateOf(expected)?.data?.templateClass
            assertWithMessage(f.id).that(IrFinanceTestSupport.ruleIdOf(r)).isEqualTo(expected)
            val isTxn = cls == "txn"
            val isCode = cls?.startsWith("otp") == true
            if (isTxn) {
                assertWithMessage(f.id).that(r).isInstanceOf(IrFinanceResult.Ledger::class.java)
            } else if (isCode) {
                assertWithMessage(f.id).that(r).isNotInstanceOf(IrFinanceResult.Ledger::class.java)
            } else {
                assertWithMessage(f.id).that(r).isInstanceOf(IrFinanceResult.NotFinance::class.java)
            }
        }
    }

    @Test
    fun `fixtures without a rule id never match a template`() {
        for (f in all.filter { it.expectRuleId == null }) {
            val id = IrFinanceTestSupport.ruleIdOf(run(f))
            assertWithMessage(f.id).that(id == null || id == "fin:generic").isTrue()
        }
    }

    @Test
    fun `a Shahr debit gives amount, balance, account, kind and the body time`() {
        val received = at(1400, 1, 2, 3, 4, 40)
        val f = all.first { it.id == "bank-shahr-debit-01" }
        val r = extractor.extract(f.sender, f.body, received) as IrFinanceResult.Ledger
        assertThat(r.direction).isEqualTo(IrDirection.DEBIT)
        assertThat(r.amountRial).isEqualTo(1_234_567L)
        assertThat(r.balanceRial).isEqualTo(9_876_543L)
        assertThat(r.account.key).isEqualTo("shahr:1000000000000")
        assertThat(r.kind).isEqualTo("purchase")
        assertThat(r.occurredAt).isEqualTo(at(1400, 1, 2, 3, 4, 5))
        assertThat(r.timeSource).isEqualTo(TimeSource.BODY)
        assertThat(r.confidence).isEqualTo(IrConfidence.TEMPLATE)
    }

    @Test
    fun `a Shahr credit and a fee debit take their kinds from the operation list`() {
        val credit = run(all.first { it.id == "bank-shahr-credit-01" }) as IrFinanceResult.Ledger
        assertThat(credit.direction).isEqualTo(IrDirection.CREDIT)
        assertThat(credit.amountRial).isEqualTo(7_654_321L)
        val fee = run(all.first { it.id == "bank-shahr-debit-05" }) as IrFinanceResult.Ledger
        assertThat(fee.kind).isEqualTo("fee")
        assertThat(fee.amountRial).isEqualTo(1_000L)
    }

    @Test
    fun `a Pasargad short row takes its direction from the sign`() {
        val r = run(all.first { it.id == "bank-pasargad-debit-03" }) as IrFinanceResult.Ledger
        assertThat(r.direction).isEqualTo(IrDirection.DEBIT)
        assertThat(r.amountRial).isEqualTo(1_234_000L)
        assertThat(r.balanceRial).isEqualTo(5_678_000L)
        val c = run(all.first { it.id == "bank-pasargad-credit-04" }) as IrFinanceResult.Ledger
        assertThat(c.direction).isEqualTo(IrDirection.CREDIT)
    }

    @Test
    fun `a dynamic password with an amount is an authorisation, never a transaction`() {
        val purchase = run(all.first { it.id == "bank-shahr-otp-01" })
        assertThat(purchase).isInstanceOf(IrFinanceResult.Authorisation::class.java)
        purchase as IrFinanceResult.Authorisation
        assertThat(purchase.kind).isEqualTo("purchase")
        assertThat(purchase.merchant).isNotEmpty()
        assertThat(purchase.amountRial).isGreaterThan(0L)
        val login = run(all.first { it.id == "bank-pasargad-security-01" })
        assertThat(login).isInstanceOf(IrFinanceResult.NotFinance::class.java)
    }

    @Test
    fun `a sender that is a person's number or a third party is not finance`() {
        val body = all.first { it.id == "bank-shahr-debit-01" }.body
        val person = extractor.extract("+989000000001", body, IrFinanceTestSupport.defaultReceivedAt)
        assertThat(person).isEqualTo(IrFinanceResult.NotFinance(null, null, "sender"))
        val brokerage = extractor.extract("9820004837", "پرداخت : 1,111,111", IrFinanceTestSupport.defaultReceivedAt)
        assertThat(brokerage).isEqualTo(IrFinanceResult.NotFinance(null, null, "sender"))
    }

    @Test
    fun `an unknown alphanumeric sender is accepted by the bank header and flagged unverified`() {
        val body = all.first { it.id == "bank-shahr-debit-01" }.body
        val r = extractor.extract("ExampleBank", body, IrFinanceTestSupport.defaultReceivedAt)
        assertThat(r).isInstanceOf(IrFinanceResult.Ledger::class.java)
        r as IrFinanceResult.Ledger
        assertThat(r.unverifiedSender).isTrue()
        assertThat(r.ruleId).isEqualTo("fin:shahr:txn")
    }

    @Test
    fun `P2 deriving twice and after a shuffle gives identical results`() {
        val first = all.associate { it.id to run(it) }
        val second = all.associate { it.id to run(it) }
        val shuffled = all.shuffled(Random(7)).associate { it.id to run(it) }
        assertThat(second).isEqualTo(first)
        assertThat(shuffled).isEqualTo(first)
    }

    @Test
    fun `P3 a code message is never a ledger entry or balance, also after spelling variants`() {
        val codeLike = all.filter { f -> templateOf(f.expectRuleId.orEmpty())?.data?.templateClass?.startsWith("otp") == true }
        assertThat(codeLike).isNotEmpty()
        for (f in codeLike) {
            val variants =
                listOf(
                    f.body,
                    f.body.replace("ی", "ي").replace("ک", "ك"),
                    f.body.replace(": ", ":  ").replace(":", " : "),
                    f.body.map { c -> if (c in '0'..'9') ('۰' + (c - '0')) else c }.joinToString(""),
                )
            for (v in variants) {
                val r = extractor.extract(f.sender, v, f.receivedAt)
                assertWithMessage(f.id).that(r).isNotInstanceOf(IrFinanceResult.Ledger::class.java)
                assertWithMessage(f.id).that(r).isNotInstanceOf(IrFinanceResult.BalanceOnly::class.java)
            }
        }
    }

    @Test
    fun `P4 no txn template matches a fixture of another class and no other class matches a txn fixture`() {
        for (f in all) {
            val expected = f.expectRuleId ?: continue
            val bank = pack.bankByKey(expected.split(':')[1]) ?: continue
            val expectedClass = templateOf(expected)?.data?.templateClass ?: continue
            val text = IrFinanceExtractor.financeText(f.body)
            for (t in bank.templates) {
                if (t.data.id == expected.split(':')[2]) continue
                val hit = t.pattern.matcher(text).matches()
                if (hit) {
                    assertWithMessage("%s also matched by %s", f.id, t.data.id)
                        .that((t.data.templateClass == "txn") == (expectedClass == "txn"))
                        .isTrue()
                }
            }
        }
    }

    @Test
    fun `a split message joins the two rows when the second starts with a line break within 120 seconds`() {
        val f = all.first { it.id == "bank-shahr-debit-01" }
        val cut = f.body.indexOf("مبلغ")
        val first = f.body.substring(0, cut).trimEnd('\n')
        val second = "\n" + f.body.substring(cut)
        val t0 = IrFinanceTestSupport.defaultReceivedAt
        val joined = extractor.extractSplit(f.sender, first, t0, second, t0 + 5_000)
        assertThat(joined).isInstanceOf(IrFinanceResult.Ledger::class.java)
        assertThat(extractor.extractSplit(f.sender, first, t0, second, t0 + 200_000)).isNull()
        assertThat(extractor.extractSplit(f.sender, first, t0, f.body.substring(cut), t0 + 5_000)).isNull()
    }

    @Test
    fun `a Shahr security ticket with an amount is not an authorisation`() {
        val f = all.first { it.id == "bank-shahr-otp-04" }
        assertThat(run(f)).isNotInstanceOf(IrFinanceResult.Authorisation::class.java)
    }
}
