package app.jubudu.domain.irfinance

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OwnTransferPairingTest {
    private val min = 60_000L
    private val t0 = 1_700_000_000_000L

    private fun row(
        id: Long,
        account: String,
        dir: IrDirection,
        amount: Long = 5_000_000L,
        at: Long = t0,
        paired: Boolean = false,
        excluded: Boolean = false,
    ) = PairingRow(id, account, dir, amount, at, paired, excluded)

    @Test
    fun `a debit and a credit on two accounts within ten minutes pair`() {
        val rows = listOf(row(1, "p:1", IrDirection.DEBIT), row(2, "p:2", IrDirection.CREDIT, at = t0 + 3 * min))
        assertThat(OwnTransferPairing.pair(rows)).containsExactly(1L to 2L)
    }

    @Test
    fun `twenty minutes apart, before the debit, another amount or the same account do not pair`() {
        val debit = row(1, "p:1", IrDirection.DEBIT)
        assertThat(OwnTransferPairing.pair(listOf(debit, row(2, "p:2", IrDirection.CREDIT, at = t0 + 20 * min)))).isEmpty()
        assertThat(OwnTransferPairing.pair(listOf(debit, row(2, "p:2", IrDirection.CREDIT, at = t0 - 1 * min)))).isEmpty()
        assertThat(OwnTransferPairing.pair(listOf(debit, row(2, "p:2", IrDirection.CREDIT, amount = 4_999_999L)))).isEmpty()
        assertThat(OwnTransferPairing.pair(listOf(debit, row(2, "p:1", IrDirection.CREDIT, at = t0 + 1 * min)))).isEmpty()
    }

    @Test
    fun `paired and excluded rows are left alone and each row is used once`() {
        val credit = row(2, "p:2", IrDirection.CREDIT, at = t0 + min)
        assertThat(OwnTransferPairing.pair(listOf(row(1, "p:1", IrDirection.DEBIT, paired = true), credit))).isEmpty()
        assertThat(OwnTransferPairing.pair(listOf(row(1, "p:1", IrDirection.DEBIT, excluded = true), credit))).isEmpty()
        val two = listOf(row(1, "p:1", IrDirection.DEBIT), row(3, "p:3", IrDirection.DEBIT, at = t0 + min), credit)
        assertThat(OwnTransferPairing.pair(two)).containsExactly(1L to 2L)
    }

    @Test
    fun `both accounts must be known when a set is given`() {
        val rows = listOf(row(1, "p:1", IrDirection.DEBIT), row(2, "p:2", IrDirection.CREDIT, at = t0 + min))
        assertThat(OwnTransferPairing.pair(rows, setOf("p:1"))).isEmpty()
        assertThat(OwnTransferPairing.pair(rows, setOf("p:1", "p:2"))).hasSize(1)
    }
}
