package app.jubudu.ui.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewestMessagePinTest {
    private fun opened(newest: Long): NewestMessagePin =
        NewestMessagePin().apply {
            assertFalse(onNewest(newest, 0))
            onScrollState(atBottom = true, newestId = newest)
        }

    @Test
    fun firstPageDoesNotScroll() {
        assertFalse(NewestMessagePin().onNewest(1, 0))
    }

    @Test
    fun sentRowLandingAfterRequestScrollsEvenWhenScrolledUp() {
        val pin = opened(1)
        pin.onScrollState(atBottom = false, newestId = 1)
        pin.request(1_000)
        assertTrue(pin.onNewest(2, 1_400))
    }

    @Test
    fun insertWhileRestingAtBottomScrollsDespiteShiftedIndex() {
        val pin = opened(1)
        // After the insert the old row sits at index 1: the list reads "not at bottom".
        pin.onScrollState(atBottom = false, newestId = 2)
        assertTrue(pin.onNewest(2, 0))
    }

    @Test
    fun readerScrolledUpIsLeftAloneWithoutRequest() {
        val pin = opened(1)
        pin.onScrollState(atBottom = false, newestId = 1)
        assertFalse(pin.onNewest(2, 0))
    }

    @Test
    fun staleRequestIsIgnored() {
        val pin = opened(1)
        pin.onScrollState(atBottom = false, newestId = 1)
        pin.request(0)
        assertFalse(pin.onNewest(2, NewestMessagePin.REQUEST_WINDOW_MS + 1))
    }

    @Test
    fun requestIsConsumedOnce() {
        val pin = opened(1)
        pin.onScrollState(atBottom = false, newestId = 1)
        pin.request(0)
        assertTrue(pin.onNewest(2, 10))
        pin.onScrollState(atBottom = false, newestId = 2)
        assertFalse(pin.onNewest(3, 20))
    }

    @Test
    fun sameNewestDoesNotScroll() {
        val pin = opened(1)
        pin.request(0)
        assertFalse(pin.onNewest(1, 10))
    }
}
