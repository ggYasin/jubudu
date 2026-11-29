package app.jubudu.data.rules

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File

/** [RegexPolicy] against the table shared with `scripts/regex_policy.py` (`scripts/test_regex_policy.py`). */
class RegexPolicyTest {
    private fun table(): List<JsonObject> {
        val file = listOf(File("../scripts/regex_policy_cases.json"), File("scripts/regex_policy_cases.json")).firstOrNull { it.exists() }
        checkNotNull(file) { "scripts/regex_policy_cases.json not found from ${File(".").absolutePath}" }
        return Json
            .parseToJsonElement(file.readText())
            .jsonObject["cases"]!!
            .jsonArray
            .map { it.jsonObject }
    }

    @Test
    fun `every case in the shared table gets exactly the expected codes`() {
        val cases = table()
        assertThat(cases.size).isAtLeast(40)
        val wrong =
            cases.mapNotNull {
                val pattern = it["pattern"]!!.jsonPrimitive.content
                val want = it["codes"]!!.jsonArray.map { code -> code.jsonPrimitive.content }
                val got = RegexPolicy.codes(pattern)
                if (got == want) null else "$pattern: expected $want, got $got"
            }
        assertThat(wrong).isEmpty()
    }
}
