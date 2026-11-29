package app.jubudu.data.db

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SearchBodyForTest {
    @Test
    fun `an english body gives null`() {
        assertThat(searchBodyFor("hello there")).isNull()
    }

    @Test
    fun `capitals and ascii punctuation alone give null`() {
        assertThat(searchBodyFor("Your OTP is 123456. Do not share it, ever!")).isNull()
    }

    @Test
    fun `a persian body with arabic yeh gives a value`() {
        assertThat(searchBodyFor("كتاب من")).isEqualTo("کتاب من")
    }

    @Test
    fun `persian digits and arabic punctuation give a value`() {
        assertThat(searchBodyFor("code ۱۲۳")).isEqualTo("code 123")
        assertThat(searchBodyFor("سلام، Hello")).isEqualTo("سلام  hello")
    }
}
