package app.jubudu

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Source contract for the delete guard: a delete on the phone's SMS/MMS
 * store may appear ONLY in `sms/TelephonyWriter.kt`, once, and only after
 * the guard check - so no other path can ever remove a message from the
 * phone's store while "Keep the phone's SMS store untouched" is on.
 *
 * Reading source cannot prove the absence of every possible bypass, so the
 * test pins the known ways to delete through a ContentResolver (direct call,
 * an aliased resolver, `with(resolver)`, a provider client, `applyBatch`,
 * `ContentProviderOperation.newDelete`) and the exact guard line. The
 * behaviour tests (`DeleteGuardTest`) prove the guard works at run time.
 */
class ProviderDeleteConventionTest {
    private val root = File("src/main/kotlin/app/jubudu")

    private val writerFile = File(root, "sms/TelephonyWriter.kt")

    private val guardLine = "if (deleteGuard.keepProviderMessages()) return 0"

    private fun sources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }

    private fun others() = sources().filter { it != writerFile }

    /** A `.delete(` call whose argument list mentions the SMS/MMS provider. */
    private val providerDeleteCall =
        Regex("""\.\s*delete\s*\(\s*(Telephony\.|Uri\.parse\(\s*"content://(mms|sms))""")

    private val bypassTokens =
        listOf(
            "applyBatch",
            "newDelete",
            "acquireContentProviderClient",
            "acquireUnstableContentProviderClient",
            "ContentProviderClient",
        )

    /** Receivers a resolver can hide behind: `contentResolver`, `resolver`, `cr`, `r`... */
    private val resolverDelete = Regex("""(?i)(contentResolver|resolver)\s*\??\s*\.\s*delete\s*\(""")

    /** `with(contentResolver) { delete(...) }` / `contentResolver.run|apply|let { delete(...) }`. */
    private val scopedDelete =
        Regex("""(?s)(with\(\s*[\w.]*[Rr]esolver\s*\)|[Rr]esolver\s*\??\.(run|apply|let|also)\s*)\s*\{[^}]*\bdelete\s*\(""")

    @Test
    fun `no resolver delete or bypass API exists outside TelephonyWriter`() {
        val offenders =
            others()
                .filter { file ->
                    val text = file.readText()
                    resolverDelete.containsMatchIn(text) ||
                        scopedDelete.containsMatchIn(text) ||
                        providerDeleteCall.containsMatchIn(text) ||
                        bypassTokens.any(text::contains)
                }.map { it.relativeTo(root).path }
                .toList()
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `any file that holds a resolver in a local val does not call delete on it`() {
        // `val r = context.contentResolver; r.delete(...)`: find the alias
        // names and look for a delete on them.
        val alias = Regex("""va[lr]\s+(\w+)\s*(:\s*\w+\s*)?=\s*[\w.]*[Cc]ontentResolver\b""")
        val offenders =
            others()
                .filter { file ->
                    val text = file.readText()
                    alias.findAll(text).any { match ->
                        Regex("""\b${Regex.escape(match.groupValues[1])}\s*\??\.\s*delete\s*\(""").containsMatchIn(text)
                    }
                }.map { it.relativeTo(root).path }
                .toList()
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `TelephonyWriter has exactly one delete and no bypass API`() {
        val text = writerFile.readText()
        val deletes = Regex("""\.\s*delete\s*\(""").findAll(text).toList()
        assertThat(deletes).hasSize(1)
        bypassTokens.forEach { assertThat(text).doesNotContain(it) }
    }

    @Test
    fun `the one delete sits after the exact, non-inverted guard line`() {
        val text = writerFile.readText()
        val function = text.substringAfter("override fun deleteBySystemIds(")
        val guardAt = function.indexOf(guardLine)
        val deleteAt = Regex("""\.\s*delete\s*\(""").find(function)?.range?.first ?: -1
        // The exact line: `keep -> return 0`. An inverted check
        // (`if (!deleteGuard...)`) does not contain it and fails here.
        assertThat(guardAt).isAtLeast(0)
        assertThat(function).doesNotContain("!deleteGuard.keepProviderMessages()")
        assertThat(deleteAt).isGreaterThan(guardAt)
        // The guard is a top-level statement of the function (an early
        // return), not nested inside the delete loop.
        val beforeGuard = function.substring(0, guardAt)
        // `function` starts inside the signature, so exactly the function's own
        // opening brace is unclosed before the guard.
        assertThat(beforeGuard.count { it == '{' }).isEqualTo(beforeGuard.count { it == '}' } + 1)
    }
}
