package app.jubudu.data.senderid

import app.jubudu.di.DataModule
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Production resolves no sender against a directory. */
class NoSenderDirectoryTest {
    @Test
    fun `the production sender lookup knows no sender`() {
        val lookup = DataModule.provideSenderIdLookup()

        assertThat(lookup).isSameInstanceAs(NoSenderDirectory)
        assertThat(lookup.lookup("VM-HDFCBK")).isNull()
    }
}
