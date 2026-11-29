package app.jubudu.data.prefs

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BlockedKeywordsPersianTest {
    @Test
    fun `keyword and body are compared in normalised form`() {
        assertThat(BlockedKeywords.matches("برنده كارت هدیه شدید", setOf("کارت هدیه"))).isTrue()
        assertThat(BlockedKeywords.matches("می‌خواهید وام", setOf("می خواهید"))).isTrue()
        assertThat(BlockedKeywords.matches("کد ۱۲۳۴ شما", setOf("کد 1234"))).isTrue()
        assertThat(BlockedKeywords.matches("سلام دوست من", setOf("کارت هدیه"))).isFalse()
    }

    @Test
    fun `duplicate check folds letter variants`() {
        assertThat(BlockedKeywords.validate("كارت", setOf("کارت"))).isEqualTo(BlockedKeywords.ValidationError.DUPLICATE)
    }
}
