package app.jubudu.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ViewOptionsTest {
    private fun spans(
        body: String,
        code: String? = null,
    ): List<String> = HighlightSpans.find(body, code).map { body.substring(it.first, it.last + 1) }

    @Test
    fun `persian amount with rial is bold`() {
        assertThat(spans("مبلغ ۱,۲۵۰,۰۰۰ ریال برداشت شد")).containsExactly("۱,۲۵۰,۰۰۰ ریال")
    }

    @Test
    fun `english amounts with word or symbol are bold`() {
        assertThat(spans("Paid 450,000 Toman and Rs. 1,200.50 and $25 today"))
            .containsExactly("450,000 Toman", "Rs. 1,200.50", "$25")
    }

    @Test
    fun `code is bold in persian and ascii digits`() {
        assertThat(spans("کد ورود: ۴۸۲۹۱۳ را به کسی ندهید", "482913")).containsExactly("۴۸۲۹۱۳")
        assertThat(spans("Your code is 482913.", "482913")).containsExactly("482913")
    }

    @Test
    fun `phone numbers dates and card fragments are not bold`() {
        assertThat(spans("Call 09000000001 on 1403/05/12 about card 6037-1234-5678-9012")).isEmpty()
        assertThat(spans("card ****1234 balance ok")).isEmpty()
    }

    @Test
    fun `code inside a longer number is not bold`() {
        assertThat(spans("ref 19482913 and 482913x", "482913")).isEmpty()
    }

    @Test
    fun `code overlapping an amount is not bolded twice`() {
        assertThat(spans("Pay 482913 Rials", "482913")).containsExactly("482913 Rials")
    }

    @Test
    fun `defaults keep the current look`() {
        val s = ViewOptions().rowStyle()
        assertThat(s.previewMaxLines).isEqualTo(2)
        assertThat(s.avatarSizeDp).isEqualTo(40)
        assertThat(s.showAvatar).isTrue()
        assertThat(s.clockTime).isFalse()
    }

    @Test
    fun `compact forces one preview line and a smaller avatar`() {
        val s = ViewOptions(density = ListDensity.COMPACT, previewLines = 2, timeStyle = RowTimeStyle.CLOCK).rowStyle()
        assertThat(s.previewMaxLines).isEqualTo(1)
        assertThat(s.avatarSizeDp).isEqualTo(32)
        assertThat(s.clockTime).isTrue()
    }

    @Test
    fun `preview lines are clamped to one or two`() {
        assertThat(ViewOptions(previewLines = 5).rowStyle().previewMaxLines).isEqualTo(2)
        assertThat(ViewOptions(previewLines = 0).rowStyle().previewMaxLines).isEqualTo(1)
    }
}
