package app.jubudu.ui.finance

import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.db.TransactionFlags
import app.jubudu.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IranFinanceDisplayTest {
    private fun tx(
        merchant: String? = null,
        kind: String? = "purchase",
        ruleId: String? = "fin:shahr:txn",
        flags: Int = 0,
    ) = TransactionEntity(
        amount = 1000.0,
        currency = "IRR",
        type = TransactionType.DEBIT,
        merchantName = merchant,
        accountNumber = "1000000000000",
        bankName = "Bank",
        timestamp = 1L,
        rawSmsId = 1L,
        kind = kind,
        ruleId = ruleId,
        flags = flags,
    )

    @Test
    fun `title is merchant then counterparty then kind label`() {
        assertThat(IranFinanceDisplay.title(tx(merchant = "Shop"), false, "Transaction")).isEqualTo("Shop")
        assertThat(IranFinanceDisplay.title(tx(merchant = "card ••1234"), false, "Transaction")).isEqualTo("Card ••1234")
        assertThat(IranFinanceDisplay.title(tx(merchant = "card ••1234"), true, "Transaction")).isEqualTo("کارت ••1234")
        assertThat(IranFinanceDisplay.title(tx(kind = "bill"), false, "Transaction")).isEqualTo("Bill")
        assertThat(IranFinanceDisplay.title(tx(kind = "bill"), true, "Transaction")).isEqualTo("قبض")
        assertThat(IranFinanceDisplay.title(tx(kind = "nonsense"), false, "Transaction")).isEqualTo("Transaction")
    }

    @Test
    fun `host rows keep the host title rule`() {
        val host = tx(kind = null, ruleId = null)
        assertThat(IranFinanceDisplay.title(host, false, "Transaction")).isEqualTo("Bank")
    }

    @Test
    fun `uncertain chip reasons`() {
        assertThat(IranFinanceDisplay.uncertainReason(tx())).isNull()
        assertThat(IranFinanceDisplay.uncertainReason(tx(flags = TransactionFlags.MERCHANT_UNCERTAIN)))
            .isEqualTo(UncertainReason.MERCHANT_MATCH)
        assertThat(IranFinanceDisplay.uncertainReason(tx(flags = TransactionFlags.GENERIC_PARSE)))
            .isEqualTo(UncertainReason.GENERIC_PARSE)
    }

    @Test
    fun `account labels use the nickname and the last four digits`() {
        assertThat(IranFinanceDisplay.accountLabel("1000000001234", null)).isEqualTo("••1234")
        assertThat(IranFinanceDisplay.accountLabel("1000000001234", "Salary")).isEqualTo("Salary ••1234")
        assertThat(IranFinanceDisplay.accountLabel("000000*5678", null)).isEqualTo("••5678")
        assertThat(IranFinanceDisplay.accountLabel("main", null)).isNull()
        assertThat(IranFinanceDisplay.accountLabel("main", "Savings")).isEqualTo("Savings")
    }
}
