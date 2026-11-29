package app.jubudu.sms

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The debug backup trigger of the emulator test exists in the debug source set only (a release
 * build merges main and release, never debug) and is guarded by the DUMP permission.
 */
class DebugOnlyBackupNowConventionTest {
    @get:Rule
    val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    private val src = File("src")

    @Test
    fun `no source set but debug mentions the backup trigger`() {
        val offenders =
            src
                .walkTopDown()
                .filter { it.isFile && !it.path.startsWith(File(src, "debug").path) && !it.path.startsWith(File(src, "test").path) }
                .filter { it.extension in setOf("xml", "kt", "java") }
                .filter { f ->
                    val text = f.readText()
                    text.contains("app.jubudu.debug.BACKUP_NOW") || text.contains("BackupNowReceiver")
                }.map { it.path }
                .toList()
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the debug manifest guards the backup receiver with DUMP`() {
        val manifest = File("src/debug/AndroidManifest.xml").readText()
        val receiver = manifest.substringAfter("app.jubudu.debug.BackupNowReceiver").substringBefore("</receiver>")
        assertThat(receiver).contains("android:permission=\"android.permission.DUMP\"")
        assertThat(receiver).contains("android:exported=\"true\"")
        assertThat(receiver).contains("app.jubudu.debug.BACKUP_NOW")
    }
}
