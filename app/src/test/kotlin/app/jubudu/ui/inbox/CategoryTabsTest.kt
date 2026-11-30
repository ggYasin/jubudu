package app.jubudu.ui.inbox

import app.jubudu.domain.model.InboxPill
import app.jubudu.domain.model.InboxPill.IMPORTANT
import app.jubudu.domain.model.InboxPill.OTP
import app.jubudu.domain.model.InboxPill.PERSONAL
import app.jubudu.domain.model.InboxPill.PROMOTIONAL
import app.jubudu.domain.model.InboxPill.SPAM
import app.jubudu.domain.model.InboxPill.UNKNOWN
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CategoryTabsTest {
    private val order = listOf(IMPORTANT, PROMOTIONAL, PERSONAL, UNKNOWN, OTP, SPAM)

    @Test
    fun `move right swaps with the next visible pill`() {
        val moved = CategoryTabs.moveAmongVisible(order, emptySet(), IMPORTANT, +1)
        assertThat(moved).containsExactly(PROMOTIONAL, IMPORTANT, PERSONAL, UNKNOWN, OTP, SPAM).inOrder()
    }

    @Test
    fun `move skips hidden neighbours`() {
        val moved = CategoryTabs.moveAmongVisible(order, setOf(PROMOTIONAL), IMPORTANT, +1)
        assertThat(moved.filterNot { it == PROMOTIONAL }.take(2)).containsExactly(PERSONAL, IMPORTANT).inOrder()
        assertThat(moved).containsExactlyElementsIn(order)
    }

    @Test
    fun `edges and hidden pills do not move`() {
        assertThat(CategoryTabs.moveAmongVisible(order, emptySet(), IMPORTANT, -1)).isEqualTo(order)
        assertThat(CategoryTabs.moveAmongVisible(order, emptySet(), SPAM, +1)).isEqualTo(order)
        assertThat(CategoryTabs.moveAmongVisible(order, setOf(OTP), OTP, -1)).isEqualTo(order)
        assertThat(CategoryTabs.canMove(order, emptySet(), IMPORTANT, -1)).isFalse()
        assertThat(CategoryTabs.canMove(order, emptySet(), IMPORTANT, +1)).isTrue()
    }

    @Test
    fun `toggle hidden is independent of order`() {
        assertThat(CategoryTabs.toggleHidden(emptySet(), SPAM)).containsExactly(SPAM)
        assertThat(CategoryTabs.toggleHidden(setOf(SPAM), SPAM)).isEmpty()
    }

    @Test
    fun `display name falls back when blank or missing`() {
        val labels = mapOf(OTP to "Codes", SPAM to "  ")
        assertThat(CategoryTabs.displayName(labels, OTP)).isEqualTo("Codes")
        assertThat(CategoryTabs.displayName(labels, SPAM)).isNull()
        assertThat(CategoryTabs.displayName(labels, IMPORTANT)).isNull()
    }

    @Test
    fun `swipe walks All then visible pills without wrapping`() {
        val visible = listOf(IMPORTANT, OTP, SPAM)
        assertThat(CategoryTabs.swipeTarget(visible, null, true)).isEqualTo(SwipeLanding(IMPORTANT))
        assertThat(CategoryTabs.swipeTarget(visible, IMPORTANT, true)).isEqualTo(SwipeLanding(OTP))
        assertThat(CategoryTabs.swipeTarget(visible, IMPORTANT, false)).isEqualTo(SwipeLanding(null))
        assertThat(CategoryTabs.swipeTarget(visible, null, false)).isNull()
        assertThat(CategoryTabs.swipeTarget(visible, SPAM, true)).isNull()
    }

    @Test
    fun `swipe with a stale selection starts from All and with no pills goes nowhere`() {
        assertThat(CategoryTabs.swipeTarget(listOf(OTP), PERSONAL as InboxPill?, true)).isEqualTo(SwipeLanding(OTP))
        assertThat(CategoryTabs.swipeTarget(emptyList(), null, true)).isNull()
    }

    @Test
    fun `gesture needs a long mostly horizontal drag and respects layout direction`() {
        assertThat(CategoryTabs.isForwardSwipe(-200f, 10f, 100f, rtl = false)).isTrue()
        assertThat(CategoryTabs.isForwardSwipe(200f, 10f, 100f, rtl = false)).isFalse()
        assertThat(CategoryTabs.isForwardSwipe(-200f, 10f, 100f, rtl = true)).isFalse()
        assertThat(CategoryTabs.isForwardSwipe(-50f, 0f, 100f, rtl = false)).isNull()
        assertThat(CategoryTabs.isForwardSwipe(-200f, 150f, 100f, rtl = false)).isNull()
    }
}
