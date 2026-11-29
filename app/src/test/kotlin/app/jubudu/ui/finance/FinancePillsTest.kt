package app.jubudu.ui.finance

import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.TransactionEntity
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.model.AccountType
import app.jubudu.domain.model.FinanceTab
import app.jubudu.domain.model.MerchantCategory
import app.jubudu.domain.model.TransactionType
import app.jubudu.ui.common.AppCalendar
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class FinancePillsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val month = YearMonth.of(2026, 7)

    private fun account(
        id: Long,
        type: AccountType,
    ) = AccountEntity(
        id = id,
        accountNumber = "000$id",
        bankName = "Bank $id",
        type = type,
        lastUpdated = 0L,
    )

    private fun tx(
        year: Int,
        monthOfYear: Int,
        day: Int,
    ) = TransactionEntity(
        id = 0,
        amount = 100.0,
        type = TransactionType.DEBIT,
        accountNumber = "1234",
        bankName = "Test Bank",
        timestamp =
            LocalDateTime
                .of(year, monthOfYear, day, 12, 0)
                .atZone(zone)
                .toInstant()
                .toEpochMilli(),
        rawSmsId = 0,
    )

    @Test
    fun `accounts and cards are split by account type`() {
        val accounts =
            listOf(
                account(1, AccountType.SAVINGS),
                account(2, AccountType.WALLET),
                account(3, AccountType.CREDIT_CARD),
            )
        val counts = FinancePills.counts(accounts, emptyList(), month, CalendarStyle(), zone)
        assertThat(counts[FinanceTab.ACCOUNTS]).isEqualTo(2)
        assertThat(counts[FinanceTab.CREDIT_CARDS]).isEqualTo(1)
    }

    @Test
    fun `transactions pill only counts the given month`() {
        val transactions =
            listOf(
                tx(2026, 7, 1),
                tx(2026, 7, 31),
                tx(2026, 6, 30),
                tx(2025, 7, 15),
            )
        val counts = FinancePills.counts(emptyList(), transactions, month, CalendarStyle(), zone)
        assertThat(counts[FinanceTab.TRANSACTIONS]).isEqualTo(2)
    }

    @Test
    fun `recharges pill counts only recharge transactions in the month`() {
        val transactions =
            listOf(
                tx(2026, 7, 1).copy(category = MerchantCategory.RECHARGE),
                tx(2026, 7, 5),
                tx(2026, 6, 30).copy(category = MerchantCategory.RECHARGE),
            )
        val counts = FinancePills.counts(emptyList(), transactions, month, CalendarStyle(), zone)
        assertThat(counts[FinanceTab.RECHARGES]).isEqualTo(1)
        assertThat(counts[FinanceTab.TRANSACTIONS]).isEqualTo(2)
    }

    @Test
    fun `empty inputs produce zero counts for every pill`() {
        val counts = FinancePills.counts(emptyList(), emptyList(), month, CalendarStyle(), zone)
        assertThat(counts.keys).containsExactlyElementsIn(FinanceTab.entries)
        assertThat(counts.values).containsExactly(0, 0, 0, 0)
    }

    @Test
    fun `with Shamsi on the pills count a Jalali month, not the Gregorian one`() {
        val shamsi = CalendarStyle(CalendarSystem.SHAMSI)
        // 1405 Azar runs from 22 Nov to 21 Dec 2026; 21 Nov 2026 is 30 Aban, outside it.
        val azar = AppCalendar.monthOf(java.time.LocalDate.of(2026, 12, 1), shamsi)
        val transactions =
            listOf(
                tx(2026, 11, 21), // 30 Aban: outside Azar although in November
                tx(2026, 11, 22), // 1 Azar
                tx(2026, 12, 21).copy(category = MerchantCategory.RECHARGE), // 30 Azar
                tx(2026, 12, 22), // 1 Dey
            )
        val counts = FinancePills.counts(emptyList(), transactions, azar, shamsi, zone)
        assertThat(counts[FinanceTab.TRANSACTIONS]).isEqualTo(2)
        assertThat(counts[FinanceTab.RECHARGES]).isEqualTo(1)
        // Gregorian December holds the last two instead.
        val december = AppCalendar.monthOf(java.time.LocalDate.of(2026, 12, 1), CalendarStyle())
        assertThat(FinancePills.counts(emptyList(), transactions, december, CalendarStyle(), zone)[FinanceTab.TRANSACTIONS]).isEqualTo(2)
    }
}
