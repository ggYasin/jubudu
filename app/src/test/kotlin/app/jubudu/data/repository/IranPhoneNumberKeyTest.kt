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
        val expected = "9000000001"
        for (form in listOf("+989000000001", "00989000000001", "989000000001", "09000000001", "9000000001")) {
            assertThat(key(form)).isEqualTo(expected)
        }
        assertThat(key("+98 900 000 0001")).isEqualTo(expected)
        assertThat(key("0900-000-0001")).isEqualTo(expected)
    }

    @Test
    fun `persian and arabic indic digits and direction marks fold to the same key`() {
        assertThat(key("‎۰۹۰۰۰۰۰۰۰۰۱")).isEqualTo("9000000001")
        assertThat(key("‏+۹۸۹۰۰۰۰۰۰۰۰۱")).isEqualTo("9000000001")
        assertThat(key("٠٩٠٠٠٠٠٠٠٠١")).isEqualTo("9000000001")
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
        assertThat(key("+989000000001", null)).isEqualTo("9000000001")
        assertThat(key("00989000000001", null)).isEqualTo("9000000001")
    }

    @Test
    fun `legacy key and loose equality fold digits`() {
        assertThat(PhoneNumberKey.legacyKey("۰۹۰۰۰۰۰۰۰۰۱"))
            .isEqualTo(PhoneNumberKey.legacyKey("09000000001"))
    }
}
