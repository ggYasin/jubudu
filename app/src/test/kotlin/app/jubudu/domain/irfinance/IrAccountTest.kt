package app.jubudu.domain.irfinance

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IrAccountTest {
    @Test
    fun `plain and dotted numbers key by all their digits`() {
        assertThat(IrAccount.of("shahr", "1000000000000")!!.key).isEqualTo("shahr:1000000000000")
        assertThat(IrAccount.of("pasargad", "000.0000.00000000.0")!!.key).isEqualTo("pasargad:" + "0".repeat(16))
        assertThat(IrAccount.of("pasargad", "‪1000.0001.00000000.1‬")!!.key).isEqualTo("pasargad:1000000100000000" + "1")
    }

    @Test
    fun `two accounts sharing their last four digits keep different keys`() {
        val a = IrAccount.of("pasargad", "111.2222.33333333.4444")!!
        val b = IrAccount.of("pasargad", "555.6666.77777777.4444")!!
        assertThat(a.tail).isEqualTo(b.tail)
        assertThat(a.key).isNotEqualTo(b.key)
    }

    @Test
    fun `an IBAN keeps its IR prefix`() {
        val iban = IrAccount.of("shahr", "‪IR000000000000000000000000‬")!!
        assertThat(iban.key).isEqualTo("shahr:IR000000000000000000000000")
        assertThat(iban.tail).isEqualTo("0000")
    }

    @Test
    fun `masked cards join the digits on both sides`() {
        assertThat(IrAccount.of("shahr", "000000******0000")!!.key).isEqualTo("shahr:000000*0000")
        assertThat(IrAccount.of("shahr", "0000000*****0000")!!.isMasked).isTrue()
        assertThat(IrAccount.of("shahr", "000000*0000")!!.tail).isEqualTo("0000")
        assertThat(IrAccount.of("shahr", "******0000")!!.key).isEqualTo("shahr:0000")
        assertThat(IrAccount.of("shahr", "******")).isNull()
    }

    @Test
    fun `persian digits and no digits`() {
        assertThat(IrAccount.of("shahr", "۱۰۰۰")!!.key).isEqualTo("shahr:1000")
        assertThat(IrAccount.of("shahr", "no digits")).isNull()
        assertThat(IrAccount.of("shahr", null)).isNull()
    }

    @Test
    fun `a bank without any account has one main account`() {
        val main = IrAccount.main("melli")
        assertThat(main.key).isEqualTo("melli:main")
        assertThat(main.tail).isEmpty()
    }
}
