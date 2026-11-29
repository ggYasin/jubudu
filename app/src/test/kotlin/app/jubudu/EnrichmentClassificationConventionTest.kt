package app.jubudu

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Classification fields reach a MessageEntity through ONE helper
 * (`withClassification`, in EnrichedClassification.kt). Assigning
 * `extractedOtp` straight from an enrichment result in MessageRepositoryImpl
 * brings back the six-copy drift the helper exists to prevent.
 */
class EnrichmentClassificationConventionTest {
    private val dir = "src/main/kotlin/app/jubudu/data/repository"

    private fun source(name: String): String =
        File("$dir/$name").takeIf { it.exists() }?.readText()
            ?: File("app/$dir/$name").readText()

    private fun codeLines(name: String): List<String> =
        source(name).lines().filter { !it.trim().startsWith("//") && !it.trim().startsWith("*") && !it.trim().startsWith("/*") }

    @Test
    fun `repository never assigns classification fields itself`() {
        val assign = Regex("""\b(extractedOtp|extractedDataJson)\s*=(?!=)""")
        assertThat(codeLines("MessageRepositoryImpl.kt").filter { assign.containsMatchIn(it) }).isEmpty()
    }

    @Test
    fun `repository does not touch the enrichment otp or the extracted encoder`() {
        val offenders =
            codeLines("MessageRepositoryImpl.kt")
                .filter { it.contains("encodeExtractedData(") || it.contains(".otpCode") }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `repository uses the helper`() {
        val uses = Regex("""\.withClassification\(""").findAll(source("MessageRepositoryImpl.kt")).count()
        assertThat(uses).isAtLeast(6)
    }

    @Test
    fun `helper file is the place that assigns it`() {
        assertThat(source("EnrichedClassification.kt")).contains("extractedOtp = enriched?.otpCode")
    }
}
