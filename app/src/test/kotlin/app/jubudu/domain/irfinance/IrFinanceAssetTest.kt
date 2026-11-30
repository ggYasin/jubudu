package app.jubudu.domain.irfinance

import app.jubudu.domain.iranrules.IranPackTestSupport
import app.jubudu.domain.iranrules.PhraseCompiler
import app.jubudu.domain.iranrules.RuleText
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** Golden test of the `finance` key of the pack asset (finance-port-spec 5.4, 7.2 P7 and P4). */
class IrFinanceAssetTest {
    private val finance = IranPackTestSupport.asset.finance

    @Test
    fun `the asset carries both banks, the generic cues and the merchant phrases`() {
        assertThat(finance.banks.map { it.key }).containsExactly("pasargad", "shahr")
        assertThat(finance.generic.guard).isNotEmpty()
        assertThat(finance.generic.balanceNot).contains("مانده معوق")
        assertThat(finance.merchants).isNotEmpty()
        assertThat(finance.banks.flatMap { it.ids }).containsNoDuplicates()
    }

    @Test
    fun `every emitted template regex compiles on the JVM with one group per listed name`() {
        for (bank in finance.banks) {
            for (t in bank.templates) {
                val pattern = runCatching { PhraseCompiler.toPattern(t.regex) }
                assertWithMessage("%s:%s", bank.key, t.id).that(pattern.exceptionOrNull()).isNull()
                val groupCount = pattern.getOrThrow().matcher("").groupCount()
                assertWithMessage("%s:%s groups", bank.key, t.id).that(groupCount).isEqualTo(t.groups.size)
                assertWithMessage("%s:%s anchored", bank.key, t.id).that(t.regex).startsWith("^")
                for (name in t.choices.keys) assertThat(t.groups).contains(name)
            }
        }
    }

    @Test
    fun `fixtures reach exactly the template they name, with the bank's sender gate`() {
        for (bank in finance.banks) {
            val rows =
                IranPackTestSupport
                    .repoFile("testdata/persian/finance/${bank.key}.jsonl")
                    .readLines()
                    .filter { it.isNotBlank() }
                    .map { Json.parseToJsonElement(it).jsonObject }
            val patterns = bank.templates.map { it to PhraseCompiler.toPattern(it.regex) }
            val hit = HashSet<String>()
            for (row in rows) {
                val id = row.text("id")
                val sender = row.text("sender").trim().lowercase()
                val text = financeText(row.text("body"))
                val matching =
                    patterns
                        .filter { (t, p) -> (t.requires != "sender" || sender in bank.ids) && p.matcher(text).matches() }
                        .map { it.first }
                val want = ruleId(row)
                if (want == null) {
                    assertWithMessage("%s expects no template", id).that(matching).isEmpty()
                    continue
                }
                assertWithMessage("first template of %s", id).that(matching.firstOrNull()?.id).isEqualTo(want)
                hit.add(want)
                val wantsTxn = bank.templates.first { it.id == want }.templateClass == "txn"
                for (t in matching) {
                    assertWithMessage("%s also matches %s", id, t.id).that(t.templateClass == "txn").isEqualTo(wantsTxn)
                }
            }
            assertThat(hit).containsExactlyElementsIn(bank.templates.map { it.id })
        }
    }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private fun ruleId(row: JsonObject): String? {
        val expect = row["expect"]?.jsonObject ?: return null
        val id = expect["ruleId"]?.jsonPrimitive ?: return null
        return id.content.substringAfterLast(':')
    }

    /** Finance text (spec 2.0): rule text, spaces collapsed, lines trimmed, trailing empty lines dropped. */
    private fun financeText(body: String): String =
        RuleText
            .of(body)
            .split('\n')
            .map { it.replace(Regex("[ \t]+"), " ").trim(' ') }
            .dropLastWhile { it.isEmpty() }
            .joinToString("\n")
}
