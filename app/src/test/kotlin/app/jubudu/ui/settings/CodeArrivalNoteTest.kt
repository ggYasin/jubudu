package app.jubudu.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.jubudu.domain.model.CodeArrivalMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The note under "When a code arrives" must agree with what each mode really does. */
@RunWith(RobolectricTestRunner::class)
class CodeArrivalNoteTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun note(mode: CodeArrivalMode) = context.getString(codeArrivalNoteRes(mode))

    @Test
    fun `copy silently does not promise a Copy button on its own notification`() {
        val text = note(CodeArrivalMode.COPY_SILENT)
        assertThat(text).contains("has no Copy button")
        // The way out for phones that block silent copy is named.
        assertThat(text).contains("Copy and notify")
    }

    @Test
    fun `the notification modes say there is a Copy button, popup says nothing is copied`() {
        assertThat(note(CodeArrivalMode.COPY_AND_NOTIFY)).contains("Copy button")
        assertThat(note(CodeArrivalMode.POPUP)).contains("Nothing is copied automatically")
        assertThat(note(CodeArrivalMode.OFF)).contains("Nothing is copied")
    }

    @Test
    fun `every mode has its own note`() {
        assertThat(CodeArrivalMode.entries.map(::note).toSet()).hasSize(CodeArrivalMode.entries.size)
    }
}
