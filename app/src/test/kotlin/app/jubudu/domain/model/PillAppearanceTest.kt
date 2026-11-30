package app.jubudu.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PillAppearanceTest {
    @Test
    fun `labels round trip and drop blanks`() {
        val stored = PillAppearance.encodeLabels(mapOf(InboxPill.OTP to " Codes ", InboxPill.SPAM to "  "))
        assertThat(PillAppearance.decodeLabels(stored)).containsExactly(InboxPill.OTP, "Codes")
    }

    @Test
    fun `label is capped and separators are stripped`() {
        assertThat(PillAppearance.cleanLabel("a\u001Eb\u001Fc\nd")).isEqualTo("abcd")
        assertThat(PillAppearance.cleanLabel("x".repeat(100))).hasLength(PillAppearance.MAX_LABEL)
    }

    @Test
    fun `icons round trip, default is not stored`() {
        val stored =
            PillAppearance.encodeIcons(
                mapOf(InboxPill.IMPORTANT to PillIcon.STAR, InboxPill.PERSONAL to PillIcon.DEFAULT),
            )
        assertThat(PillAppearance.decodeIcons(stored)).containsExactly(InboxPill.IMPORTANT, PillIcon.STAR)
    }

    @Test
    fun `decoding is lenient`() {
        assertThat(PillAppearance.decodeLabels(null)).isEmpty()
        assertThat(PillAppearance.decodeIcons("")).isEmpty()
        assertThat(PillAppearance.decodeIcons("GONE\u001FSTAR\u001EOTP\u001FNOPE\u001Ejunk")).isEmpty()
    }
}
