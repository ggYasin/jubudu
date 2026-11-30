package app.jubudu.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test

/** Iranian Rial: stored in Rial, shown in Toman (rounded half away from zero) or Rial. */
class MoneyFormatIranTest {
    private val toman = "تومان"
    private val rial = "ریال"

    @After
    fun resetDisplay() {
        MoneyFormat.iranDisplay = IranDisplay()
    }

    @Test
    fun `IRR is in the catalogue with the symbol after the number and no minor units`() {
        val irr = CurrencyCatalog.of("IRR")
        assertThat(CurrencyCatalog.isKnown("IRR")).isTrue()
        assertThat(irr.symbolAfter).isTrue()
        assertThat(irr.minorUnits).isEqualTo(0)
        assertThat(irr.indianGrouping).isFalse()
        assertThat(irr.symbol).isEqualTo(rial)
        assertThat(CurrencyCatalog.isKnown("IRT")).isFalse() // Toman is a display unit, never a stored code
        assertThat(CurrencyCatalog.INR.symbolAfter).isFalse()
    }

    @Test
    fun `Toman is Rial divided by ten, grouped by three`() {
        assertThat(MoneyFormat.formatIran(1_234_560.0, IranUnit.TOMAN, persianDigits = false)).isEqualTo("123,456 $toman")
        assertThat(MoneyFormat.formatIran(0.0, IranUnit.TOMAN, persianDigits = false)).isEqualTo("0 $toman")
        assertThat(MoneyFormat.formatIran(12_345_678_900.0, IranUnit.TOMAN, persianDigits = false)).isEqualTo("1,234,567,890 $toman")
    }

    @Test
    fun `rounding is half away from zero`() {
        assertThat(MoneyFormat.formatIran(1_234_565.0, IranUnit.TOMAN, false)).isEqualTo("123,457 $toman")
        assertThat(MoneyFormat.formatIran(1_234_564.0, IranUnit.TOMAN, false)).isEqualTo("123,456 $toman")
        assertThat(MoneyFormat.formatIran(-1_234_565.0, IranUnit.TOMAN, false)).isEqualTo("-123,457 $toman")
        assertThat(MoneyFormat.formatIran(4.0, IranUnit.TOMAN, false)).isEqualTo("0 $toman")
        assertThat(MoneyFormat.formatIran(-4.0, IranUnit.TOMAN, false)).isEqualTo("0 $toman")
        assertThat(MoneyFormat.formatIran(5.0, IranUnit.TOMAN, false)).isEqualTo("1 $toman")
    }

    @Test
    fun `Rial shows the stored figure`() {
        assertThat(MoneyFormat.formatIran(1_234_567.0, IranUnit.RIAL, false)).isEqualTo("1,234,567 $rial")
    }

    @Test
    fun `Persian digits use the Persian group mark`() {
        assertThat(MoneyFormat.formatIran(1_234_570.0, IranUnit.TOMAN, persianDigits = true))
            .isEqualTo("۱۲۳٬۴۵۷ $toman")
    }

    @Test
    fun `signed forms`() {
        assertThat(MoneyFormat.formatIran(50_000.0, IranUnit.TOMAN, false, signed = true)).isEqualTo("+5,000 $toman")
        assertThat(MoneyFormat.formatIran(-50_000.0, IranUnit.TOMAN, false, signed = true)).isEqualTo("−5,000 $toman")
    }

    @Test
    fun `the existing entry points route IRR through the user's display setting`() {
        assertThat(MoneyFormat.format(1_000_000.0, "IRR")).isEqualTo("100,000 $toman")
        assertThat(MoneyFormat.signed(1_000_000.0, positive = false, currencyCode = "IRR")).isEqualTo("−100,000 $toman")
        assertThat(MoneyFormat.signed(1_000_000.0, positive = true, currencyCode = "IRR")).isEqualTo("+100,000 $toman")
        // never the lakh or million compact form
        assertThat(MoneyFormat.compact(1_234_560_000.0, "IRR")).isEqualTo("123,456,000 $toman")
        MoneyFormat.iranDisplay = IranDisplay(IranUnit.RIAL, persianDigits = false)
        assertThat(MoneyFormat.format(1_000_000.0, "IRR")).isEqualTo("1,000,000 $rial")
    }

    @Test
    fun `masked balance carries no magnitude`() {
        assertThat(MoneyFormat.mask("IRR")).isEqualTo("•••••• $toman")
        assertThat(MoneyFormat.mask("INR")).isEqualTo("₹ ••••••")
    }

    @Test
    fun `rupees are untouched by the Iranian display setting`() {
        MoneyFormat.iranDisplay = IranDisplay(IranUnit.RIAL, persianDigits = true)
        assertThat(MoneyFormat.format(123456.78, "INR")).isEqualTo("₹1,23,456.78")
    }
}
