package app.jubudu

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Source contract for the delete guard: a `delete` on the phone's SMS/MMS
 * store (a ContentResolver delete) may appear ONLY in `sms/TelephonyWriter.kt`,
 * once, and only after the guard check - so no other path can ever remove a
 * message from the phone's store while "Keep the phone's SMS store untouched"
 * is on.
 */
class ProviderDeleteConventionTest {
    private val root = File("src/main/kotlin/app/jubudu")

    private val resolverDelete = Regex("""(?i)(contentResolver|resolver)\s*(\?)?\.\s*delete\s*\(""")

    @Test
    fun `no ContentResolver delete exists outside TelephonyWriter`() {
        val offenders =
            root
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" && it.name != "TelephonyWriter.kt" }
                .filter { resolverDelete.containsMatchIn(it.readText()) }
                .map { it.relativeTo(root).path }
                .toList()
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `the one ContentResolver delete in TelephonyWriter sits after the guard check`() {
        val text = File(root, "sms/TelephonyWriter.kt").readText()
        val deletes = resolverDelete.findAll(text).toList()
        assertThat(deletes).hasSize(1)
        val function = text.substringAfter("override fun deleteBySystemIds(")
        val guardAt = function.indexOf("deleteGuard.keepProviderMessages()")
        val deleteAt = resolverDelete.find(function)?.range?.first ?: -1
        assertThat(guardAt).isAtLeast(0)
        assertThat(deleteAt).isGreaterThan(guardAt)
        // The guard check returns early, before the loop that deletes.
        assertThat(function.substring(guardAt, deleteAt)).contains("return 0")
    }

    @Test
    fun `no other file bypasses the guard through the provider delete API`() {
        val offenders =
            root
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" && it.name != "TelephonyWriter.kt" }
                .filter { Regex("""(?i)\bdelete\s*\(\s*Telephony\.|ContentProviderOperation\.newDelete""").containsMatchIn(it.readText()) }
                .map { it.relativeTo(root).path }
                .toList()
        assertThat(offenders).isEmpty()
    }
}
