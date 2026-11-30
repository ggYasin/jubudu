package app.jubudu.ui.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IranBankIconsTest {
    @Test
    fun `stored bank names map to their key`() {
        assertEquals("shahr", IranBankIcons.keyFor("بانک شهر"))
        assertEquals("pasargad", IranBankIcons.keyFor("بانک پاسارگاد"))
        assertEquals("melli", IranBankIcons.keyFor("بانک ملی ایران"))
        assertEquals("parsian", IranBankIcons.keyFor("بانک پارسيان"))
        assertEquals("toseesaderat", IranBankIcons.keyFor("بانک توسعه صادرات"))
        assertEquals("saderat", IranBankIcons.keyFor("بانک صادرات"))
        assertEquals("karafarin", IranBankIcons.keyFor("بانک کارآفرین"))
    }

    @Test
    fun `sender ids map to their key`() {
        assertEquals("mellat", IranBankIcons.keyFor("Bank Mellat"))
        assertEquals("tejarat", IranBankIcons.keyFor("+98200070"))
        assertEquals("sepah", IranBankIcons.keyFor("BankSepah"))
    }

    @Test
    fun `unknown text has no icon`() {
        assertNull(IranBankIcons.keyFor("Snapp"))
        assertNull(IranBankIcons.keyFor("بانک"))
        assertNull(IranBankIcons.keyFor(null))
        assertNull(IranBankIcons.keyFor(""))
    }

    @Test
    fun `every bank key is unique and has a label`() {
        val keys = IranBankIcons.all.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(IranBankIcons.all.all { it.label.isNotBlank() })
    }
}
