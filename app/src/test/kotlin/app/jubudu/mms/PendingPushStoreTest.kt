package app.jubudu.mms

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PendingPushStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun reset() {
        PendingPushStore.startMs = Long.MAX_VALUE
        PendingPushStore.pending(context).forEach { it.file.delete() }
    }

    @Test
    fun `only pushes older than the process start are retried`() {
        PendingPushStore.save(context, byteArrayOf(1, 2), 1_000L, null)
        PendingPushStore.save(context, byteArrayOf(3, 4), 5_000L, 2)
        PendingPushStore.startMs = 2_000L

        assertThat(PendingPushStore.pending(context).map { it.timestampMs }).containsExactly(1_000L)
    }
}
