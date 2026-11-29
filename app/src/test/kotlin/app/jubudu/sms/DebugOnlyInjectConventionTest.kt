package app.jubudu.sms

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * The SMS inject entry exists in the debug source set only, so it cannot be
 * in a release build (release merges main + release, never debug), and it is
 * protected by the DUMP permission.
 */
class DebugOnlyInjectConventionTest {
    private val src = File("src")

    @Test
    fun `no source set but debug mentions the inject entry`() {
        val offenders =
            src
                .walkTopDown()
                .filter { it.isFile && !it.path.startsWith(File(src, "debug").path) && !it.path.startsWith(File(src, "test").path) }
                .filter { it.extension in setOf("xml", "kt", "java") }
                .filter { f ->
                    val text = f.readText()
                    text.contains("INJECT_SMS") || text.contains("InjectSmsReceiver")
                }.map { it.path }
                .toList()
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the debug manifest guards the inject receiver with DUMP`() {
        val manifest = File("src/debug/AndroidManifest.xml").readText()
        val receiver = manifest.substringAfter("<receiver").substringBefore("</receiver>")
        assertThat(receiver).contains("android:name=\"app.jubudu.debug.InjectSmsReceiver\"")
        assertThat(receiver).contains("android:permission=\"android.permission.DUMP\"")
        assertThat(receiver).contains("android:exported=\"true\"")
        assertThat(receiver).contains("app.jubudu.debug.INJECT_SMS")
    }
}
