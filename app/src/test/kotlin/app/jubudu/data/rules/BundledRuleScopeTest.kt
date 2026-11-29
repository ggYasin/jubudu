package app.jubudu.data.rules

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/** Pins [BundledRuleScope] to the rule folders it stands for. */
class BundledRuleScopeTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val rulesDir =
        listOf(File("rules"), File("../rules"))
            .first { File(it, "india/generic").isDirectory }

    private val genericDir = File(rulesDir, "india/generic")
    private val iranDir = File(rulesDir, "iran")

    /** Every rule document under `rules/`; the other JSON files there have no "rules" array of rules. */
    private fun rulesByFile(): Map<File, List<RuleDefinition>> =
        listOf("india", "iran", "pakistan", "vietnam")
            .flatMap { File(rulesDir, it).walkTopDown().filter { f -> f.extension == "json" }.toList() }
            .associateWith { json.decodeFromString(RuleDocument.serializer(), it.readText()).rules }

    private fun rule(id: String) = RuleDefinition(id = id, action = RuleAction(category = "otp"))

    @Test
    fun `every region folder of rules is covered by this test`() {
        val folders = rulesDir.listFiles { f -> f.isDirectory }.orEmpty().map { it.name }
        // A new country folder must be added to rulesByFile.
        assertThat(folders).containsExactly("brands", "india", "iran", "pakistan", "sender_ids", "tables", "vietnam")
    }

    @Test
    fun `every generic rule is kept`() {
        val generic = rulesByFile().filterKeys { it.parentFile == genericDir }.values.flatten()
        assertThat(generic).isNotEmpty()
        assertThat(generic.filterNot(BundledRuleScope::keeps).map { it.id }).isEmpty()
    }

    @Test
    fun `no rule from any other folder is kept`() {
        val others = rulesByFile().filterKeys { it.parentFile != genericDir && !it.startsWith(iranDir) }
        assertThat(others).isNotEmpty()
        for ((file, rules) in others) {
            assertWithMessage(file.path)
                .that(rules.filter(BundledRuleScope::keeps).map { it.id })
                .isEmpty()
        }
    }

    @Test
    fun `every rule of the Iranian folder is kept`() {
        // Empty until the first Iranian pack lands.
        val iranian = rulesByFile().filterKeys { it.startsWith(iranDir) }.values.flatten()
        assertThat(iranian.filterNot(BundledRuleScope::keeps).map { it.id }).isEmpty()
    }

    @Test
    fun `an Iranian rule is kept`() {
        assertThat(BundledRuleScope.keeps(rule("ir-example-01"))).isTrue()
    }

    @Test
    fun `an id that only contains a kept prefix is not kept`() {
        assertThat(BundledRuleScope.keeps(rule("hdfc-generic-01"))).isFalse()
        assertThat(BundledRuleScope.keeps(rule("fair-ir-01"))).isFalse()
    }
}
