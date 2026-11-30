package app.jubudu.domain.irfinance

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MerchantJoinTest {
    private val min = 60_000L
    private val t0 = 1_700_000_000_000L
    private val settings =
        JoinSettings(
            feeCapRial = 100_000L,
            purchaseDebitKinds = setOf("purchase", "bill", "other"),
            transferDebitKinds = setOf("card-transfer", "paya"),
        )

    private fun debit(
        amount: Long = 1_234_000L,
        kind: String = "purchase",
        at: Long = t0,
    ) = JoinDebit(1, "shahr", amount, at, kind)

    private fun auth(
        id: Long,
        merchant: String? = "فروشگاه نمونه",
        amount: Long = 1_234_000L,
        at: Long = t0 - 2 * min,
        kind: String = "purchase",
        card: String? = null,
    ) = JoinAuthorisation(id, "shahr", kind, amount, merchant, card, at)

    @Test
    fun `an exact amount inside the window joins and names the merchant`() {
        val r = MerchantJoin.join(debit(), listOf(auth(10)), emptySet(), settings)!!
        assertThat(r.authorisationId).isEqualTo(10)
        assertThat(r.merchantName).isEqualTo("فروشگاه نمونه")
        assertThat(r.uncertain).isFalse()
    }

    @Test
    fun `the window runs from 15 minutes before to 2 minutes after`() {
        assertThat(MerchantJoin.join(debit(), listOf(auth(1, at = t0 - 16 * min)), emptySet(), settings)).isNull()
        assertThat(MerchantJoin.join(debit(), listOf(auth(1, at = t0 - 15 * min)), emptySet(), settings)).isNotNull()
        assertThat(MerchantJoin.join(debit(), listOf(auth(1, at = t0 + 2 * min)), emptySet(), settings)).isNotNull()
        assertThat(MerchantJoin.join(debit(), listOf(auth(1, at = t0 + 3 * min)), emptySet(), settings)).isNull()
    }

    @Test
    fun `a purchase code needs the same amount, a transfer code allows a fee up to the cap`() {
        assertThat(MerchantJoin.join(debit(amount = 1_234_001L), listOf(auth(1)), emptySet(), settings)).isNull()
        val transfer = auth(2, merchant = null, kind = "card-transfer", card = "000000*1234")
        val d = debit(amount = 1_264_000L, kind = "card-transfer")
        val r = MerchantJoin.join(d, listOf(transfer), emptySet(), settings)!!
        assertThat(r.counterparty).isEqualTo("card ••1234")
        assertThat(MerchantJoin.join(debit(amount = 1_334_001L, kind = "card-transfer"), listOf(transfer), emptySet(), settings)).isNull()
        assertThat(MerchantJoin.join(debit(amount = 1_000_000L, kind = "card-transfer"), listOf(transfer), emptySet(), settings)).isNull()
    }

    @Test
    fun `a debit of an incompatible kind does not join`() {
        assertThat(MerchantJoin.join(debit(kind = "fee"), listOf(auth(1)), emptySet(), settings)).isNull()
        assertThat(MerchantJoin.join(debit(kind = "unknown"), listOf(auth(1)), emptySet(), settings)).isNotNull()
    }

    @Test
    fun `two codes with the same amount give the latest, and different merchants are uncertain`() {
        val same = listOf(auth(1, at = t0 - 5 * min), auth(2, at = t0 - 1 * min))
        val r = MerchantJoin.join(debit(), same, emptySet(), settings)!!
        assertThat(r.authorisationId).isEqualTo(2)
        assertThat(r.uncertain).isFalse()
        val different = listOf(auth(1, merchant = "الف", at = t0 - 5 * min), auth(2, merchant = "ب", at = t0 - 1 * min))
        val u = MerchantJoin.join(debit(), different, emptySet(), settings)!!
        assertThat(u.authorisationId).isEqualTo(2)
        assertThat(u.uncertain).isTrue()
    }

    @Test
    fun `an exact amount beats a later record with a fee-sized difference`() {
        val exact = auth(1, kind = "paya", merchant = null, amount = 1_234_000L, at = t0 - 5 * min)
        val near = auth(2, kind = "paya", merchant = null, amount = 1_200_000L, at = t0 - 1 * min)
        val d = debit(kind = "paya")
        assertThat(MerchantJoin.join(d, listOf(exact, near), emptySet(), settings)!!.authorisationId).isEqualTo(1)
    }

    @Test
    fun `a record used by another debit is skipped`() {
        assertThat(MerchantJoin.join(debit(), listOf(auth(1)), setOf(1L), settings)).isNull()
    }

    @Test
    fun `another bank's record never joins and a long merchant is cut to 40 characters`() {
        val other = auth(1).copy(bank = "pasargad")
        assertThat(MerchantJoin.join(debit(), listOf(other), emptySet(), settings)).isNull()
        val long = auth(2, merchant = "x".repeat(60))
        assertThat(MerchantJoin.join(debit(), listOf(long), emptySet(), settings)!!.merchantName).hasLength(40)
    }

    @Test
    fun `late fix-up gives the record to the oldest debit that takes it`() {
        val a = auth(5, at = t0 + 1 * min)
        val older = JoinDebit(1, "shahr", 1_234_000L, t0, "purchase")
        val newer = JoinDebit(2, "shahr", 1_234_000L, t0 + 1 * min, "purchase")
        val r = MerchantJoin.lateFixUp(a, listOf(newer, older), { listOf(a) }, emptySet(), settings)!!
        assertThat(r.first).isEqualTo(1)
        assertThat(r.second.authorisationId).isEqualTo(5)
    }

    @Test
    fun `settings come from the bank data`() {
        val bank = IrFinanceTestSupport.pack.bankByKey("shahr")!!.data
        val s = JoinSettings.of(bank)
        assertThat(s.feeCapRial).isEqualTo(100_000L)
        assertThat(s.purchaseDebitKinds).contains("purchase")
        assertThat(s.transferDebitKinds).contains("card-transfer")
    }

    @Test
    fun `two debits and two codes with equal amounts pair oldest first with exclusivity`() {
        val a1 = auth(1, merchant = "الف", at = t0 - 3 * min)
        val a2 = auth(2, merchant = "ب", at = t0 - 1 * min)
        val d1 = JoinDebit(11, "shahr", 1_234_000L, t0, "purchase")
        val d2 = JoinDebit(12, "shahr", 1_234_000L, t0 + min, "purchase")
        val peers = listOf(d1, d2)
        val first = MerchantJoin.join(d1, listOf(a1, a2), emptySet(), settings, peers)!!
        assertThat(first.authorisationId).isEqualTo(1)
        val second = MerchantJoin.join(d2, listOf(a1, a2), setOf(1L), settings, peers)!!
        assertThat(second.authorisationId).isEqualTo(2)
        // The same two debits in the other arrival order still pair oldest debit with the earliest code.
        val late = MerchantJoin.lateFixUp(a2, peers, { listOf(a1, a2) }, setOf(1L), settings)!!
        assertThat(late.first).isEqualTo(12L)
    }

    @Test
    fun `a lone debit with two codes keeps taking the latest`() {
        val codes = listOf(auth(1, at = t0 - 5 * min), auth(2, at = t0 - 1 * min))
        val r = MerchantJoin.join(debit(), codes, emptySet(), settings, listOf(debit()))!!
        assertThat(r.authorisationId).isEqualTo(2)
    }
}
