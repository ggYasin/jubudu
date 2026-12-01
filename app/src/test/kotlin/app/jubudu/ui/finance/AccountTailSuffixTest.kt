package app.jubudu.ui.finance

import app.jubudu.data.db.AccountEntity
import app.jubudu.domain.model.AccountType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AccountTailSuffixTest {
    private fun acc(
        id: Long,
        number: String,
        bank: String,
    ) = AccountEntity(id = id, accountNumber = number, bankName = bank, type = AccountType.SAVINGS, lastUpdated = 0L)

    @Test
    fun `equal tails of one bank are numbered in creation order`() {
        val s = AccountTailSuffix.of(listOf(acc(5, "1000000001234", "Bank A"), acc(2, "2000000001234", "Bank A"), acc(3, "1234", "Bank B")))
        assertThat(s).containsExactly(2L, " (1)", 5L, " (2)")
    }

    @Test
    fun `unique tails get no suffix`() {
        assertThat(AccountTailSuffix.of(listOf(acc(1, "1111", "A"), acc(2, "2222", "A")))).isEmpty()
    }
}
