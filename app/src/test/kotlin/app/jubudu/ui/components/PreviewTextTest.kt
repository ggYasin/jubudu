package app.jubudu.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PreviewTextTest {
    @Test
    fun `line breaks and whitespace runs become single spaces`() {
        assertThat(PreviewText.flatten("Your code:\n12345\r\n\nDo not\tshare  it\n")).isEqualTo("Your code: 12345 Do not share it")
        assertThat(PreviewText.flatten("خرید\u2028مبلغ\u0085۱۲۰")).isEqualTo("خرید مبلغ ۱۲۰")
    }

    @Test
    fun `a flattened Persian preview still resolves right-to-left in an English UI`() {
        val preview = PreviewText.of("\n۱۲۳۴ ۵۶۷۸\nکارت شما")
        assertThat(MessageTextDirection.resolve(preview, LayoutDirection.Ltr)).isEqualTo(LayoutDirection.Rtl)
    }

    @Test
    fun `spaced digit groups are isolated left-to-right, dates and single numbers are not`() {
        assertThat(PreviewText.numberGroupRanges("کارت 6037 9918 1234 5678 برداشت")).hasSize(1)
        assertThat(PreviewText.numberGroupRanges("واریز ۵۰۰۰۰ ریال")).isEmpty()
        assertThat(PreviewText.numberGroupRanges("تاریخ 1403/09/18 12:30")).isEmpty()
        assertThat(PreviewText.of("کارت 6037 9918 مانده").text).isEqualTo("کارت \u20666037 9918\u2069 مانده")
    }

    @Test
    fun `isolating keeps the bold highlight on the same characters`() {
        val bold = SpanStyle(fontWeight = FontWeight.Bold)
        val text = AnnotatedString.Builder("کد 12 34 تایید").apply { addStyle(bold, 3, 8) }.toAnnotatedString()
        val out = PreviewText.isolateNumberGroups(text)
        val span = out.spanStyles.single()
        assertThat(out.text.substring(span.start, span.end).filter { it.isDigit() || it == ' ' }).isEqualTo("12 34")
    }
}
