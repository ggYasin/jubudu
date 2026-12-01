package app.jubudu.ui.navigation

import android.os.Bundle
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SavedStateGuardTest {
    @Test
    fun `state from the same version is kept`() {
        val b = Bundle().also { SavedStateGuard.stamp(it, 42) }
        assertThat(SavedStateGuard.usable(b, 42)).isSameInstanceAs(b)
    }

    @Test
    fun `state from another version or unstamped state is dropped`() {
        val b = Bundle().also { SavedStateGuard.stamp(it, 41) }
        assertThat(SavedStateGuard.usable(b, 42)).isNull()
        assertThat(SavedStateGuard.usable(Bundle(), 42)).isNull()
        assertThat(SavedStateGuard.usable(null, 42)).isNull()
    }
}
