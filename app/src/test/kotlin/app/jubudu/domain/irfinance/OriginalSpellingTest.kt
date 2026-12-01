package app.jubudu.domain.irfinance

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OriginalSpellingTest {
    @Test
    fun `keeps Arabic letters, ZWNJ and Persian digits of the original`() {
        val body = "خرید از كافي‌شاپ ۱۲\n مبلغ"
        val normalised = "کافی شاپ 12"
        assertThat(OriginalSpelling.of(body, normalised)).isEqualTo("كافي‌شاپ ۱۲")
    }

    @Test
    fun `collapsed spaces still match the original gap`() {
        assertThat(OriginalSpelling.of("at   Shop  One now", "Shop One")).isEqualTo("Shop  One")
    }

    @Test
    fun `an unlocatable span is returned unchanged`() {
        assertThat(OriginalSpelling.of("nothing here", "Missing")).isEqualTo("Missing")
    }
}
