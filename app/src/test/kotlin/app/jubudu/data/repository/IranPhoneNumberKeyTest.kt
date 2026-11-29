package app.jubudu.data.repository

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Iran region (country code 98, trunk 0, 10-digit national number). All numbers are synthetic. */
class IranPhoneNumberKeyTest {
    private fun key(
        sender: String,
        region: String? = "IR",
    ) = SenderNormalizer.normalize(sender, region)

    @Test
    fun `every spelling of one mobile number gives one key`() {
        val expected = "9123456789"
        for (form in listOf("+989123456789", "00989123456789", "989123456789", "09123456789", "9123456789")) {
            assertThat(key(form)).isEqualTo(expected)
        }
        assertThat(key("+98 912 345 6789")).isEqualTo(expected)
        assertThat(key("0912-345-6789")).isEqualTo(expected)
    }

    @Test
    fun `persian and arabic indic digits and direction marks fold to the same key`() {
        assertThat(key("‎۰۹۱۲۳۴۵۶۷۸۹")).isEqualTo("9123456789")
        assertThat(key("‏+۹۸۹۱۲۳۴۵۶۷۸۹")).isEqualTo("9123456789")
        assertThat(key("٠٩١٢٣٤٥٦٧٨٩")).isEqualTo("9123456789")
    }

    @Test
    fun `landline with area code`() {
        val expected = "2112345678"
        for (form in listOf("+982112345678", "00982112345678", "982112345678", "02112345678", "2112345678", "021 1234 5678")) {
            assertThat(key(form)).isEqualTo(expected)
        }
    }

    @Test
    fun `short service numbers and alphanumeric ids are unchanged`() {
        assertThat(key("1000")).isEqualTo("1000")
        assertThat(key("3000123")).isEqualTo("3000123")
        assertThat(key("50001234")).isEqualTo("50001234")
        assertThat(key("999")).isEqualTo("999")
        assertThat(key("MyBank")).isEqualTo("MYBANK")
        assertThat(key("Bank-Mellat")).isEqualTo("BANK-MELLAT")
    }

    @Test
    fun `without a region the plus and 00 forms still reduce`() {
        assertThat(key("+989123456789", null)).isEqualTo("9123456789")
        assertThat(key("00989123456789", null)).isEqualTo("9123456789")
    }

    @Test
    fun `legacy key and loose equality fold digits`() {
        assertThat(PhoneNumberKey.legacyKey("۰۹۱۲۳۴۵۶۷۸۹"))
            .isEqualTo(PhoneNumberKey.legacyKey("09123456789"))
    }
}
