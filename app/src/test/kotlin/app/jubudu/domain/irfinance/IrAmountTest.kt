package app.jubudu.domain.irfinance

import app.jubudu.domain.calendar.ShamsiText
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class IrAmountTest {
    @Test
    fun `grouped and plain amounts parse to Rial`() {
        assertThat(IrAmount.parse("1,234,567")).isEqualTo(1_234_567L)
        assertThat(IrAmount.parse("1234567")).isEqualTo(1_234_567L)
        assertThat(IrAmount.parse("101.010")).isEqualTo(101_010L)
        assertThat(IrAmount.parse("1،000")).isEqualTo(1_000L)
        assertThat(IrAmount.parse("۱٬۲۳۴")).isNull() // U+066C is not a separator here (finance text maps it first)
        assertThat(IrAmount.parse("۱,۲۳۴")).isEqualTo(1_234L)
    }

    @Test
    fun `unit words multiply`() {
        assertThat(IrAmount.parse("4,321", IrAmount.unitOf("تومان")!!)).isEqualTo(43_210L)
        assertThat(IrAmount.parse("500", IrAmount.unitOf("هزار ریال")!!)).isEqualTo(500_000L)
        assertThat(IrAmount.parse("5", IrAmount.unitOf("هزار تومان")!!)).isEqualTo(50_000L)
        assertThat(IrAmount.unitOf("ریال")).isEqualTo(IrUnit.RIAL)
        assertThat(IrAmount.unitOf("dollar")).isNull()
        assertThat(IrAmount.unitOf(null)).isNull()
    }

    @Test
    fun `bad groupings and implausible values are rejected`() {
        assertThat(IrAmount.parse("2,46,801")).isNull() // Indian grouping
        assertThat(IrAmount.parse("1,234.567")).isNull() // mixed separators
        assertThat(IrAmount.parse("12.5")).isNull() // never a fraction
        assertThat(IrAmount.parse("1,2345")).isNull()
        assertThat(IrAmount.parse("0")).isNull()
        assertThat(IrAmount.parse("")).isNull()
        assertThat(IrAmount.parse("00/01/02")).isNull()
        assertThat(IrAmount.parse("100,000,000,000,001")).isNull() // over 10^14
        assertThat(IrAmount.parse("100,000,000,000,000")).isEqualTo(IrAmount.MAX_RIAL)
        assertThat(IrAmount.parse("999,999,999,999,999", IrUnit.THOUSAND_TOMAN)).isNull() // no overflow
        assertThat(IrAmount.parse("12345678901234567890")).isNull()
    }

    @Test
    fun `a sign belongs to the amount only when it touches it`() {
        assertThat(IrAmount.parseSigned("-135,790")).isEqualTo(IrSignedAmount(135_790L, negative = true))
        assertThat(IrAmount.parseSigned("2,468-")).isEqualTo(IrSignedAmount(2_468L, negative = true))
        assertThat(IrAmount.parseSigned("+7,070,707")).isEqualTo(IrSignedAmount(7_070_707L, negative = false))
        assertThat(IrAmount.parseSigned("1,000")).isEqualTo(IrSignedAmount(1_000L, negative = false))
        assertThat(IrAmount.parseSigned("-1,000-")).isNull()
        assertThat(IrAmount.parseSigned("-")).isNull()
    }

    @Test
    fun `balances may be zero or negative`() {
        assertThat(IrAmount.parseBalance("0")).isEqualTo(0L)
        assertThat(IrAmount.parseBalance("9,876,543")).isEqualTo(9_876_543L)
        assertThat(IrAmount.parseBalance("-1,500")).isEqualTo(-1_500L)
        assertThat(IrAmount.parseBalance("1,500-")).isEqualTo(-1_500L)
        assertThat(IrAmount.parseBalance("1,50")).isNull()
    }

    /** P5: a random Long in 1..10^13 written with each separator and each digit set parses back. */
    @Test
    fun `amount grammar round trip`() {
        val random = Random(20261130)
        repeat(3_000) {
            val value = 1 + random.nextLong(10_000_000_000_000L)
            for (separator in charArrayOf(',', '.', '،')) {
                val text = IrAmount.groupedText(value, separator)
                assertThat(IrAmount.parse(text)).isEqualTo(value)
                assertThat(IrAmount.parse(ShamsiText.toPersianDigits(text))).isEqualTo(value)
            }
            assertThat(IrAmount.parse(value.toString())).isEqualTo(value)
        }
    }
}
